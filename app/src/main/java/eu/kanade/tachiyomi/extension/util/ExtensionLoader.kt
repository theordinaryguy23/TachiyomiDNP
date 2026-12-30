package eu.kanade.tachiyomi.extension.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import dalvik.system.PathClassLoader
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.LoadResult
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.util.lang.Hash
import eu.kanade.tachiyomi.util.system.ChildFirstPathClassLoader
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import timber.log.Timber
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Class that handles the loading of the extensions installed in the system.
 */
@SuppressLint("PackageManagerGetSignatures")
internal object ExtensionLoader {
    private val preferences: PreferencesHelper by injectLazy()
    private val trustExtension: TrustExtension by injectLazy()
    private val loadNsfwSource by lazy {
        preferences.showNsfwSources().get()
    }

    private const val EXTENSION_FEATURE = "tachiyomi.extension"
    private const val METADATA_SOURCE_CLASS = "tachiyomi.extension.class"
    private const val METADATA_SOURCE_FACTORY = "tachiyomi.extension.factory"
    private const val METADATA_NSFW = "tachiyomi.extension.nsfw"
    private const val METADATA_NAME = "tachiyomi.extension.name"
    private const val METADATA_EXTENSION_LIB = "tachiyomi.extension.lib.version"
    private const val METADATA_CONTENT_WARNING = "tachiyomi.extension.content.warning"
    const val LIB_VERSION_MIN = 1.3
    const val LIB_VERSION_MAX = 1.6
    private val SUPPORTED_LIB_VERSIONS = LIB_VERSION_MIN..LIB_VERSION_MAX

    @Suppress("DEPRECATION")
    private val PACKAGE_FLAGS =
        PackageManager.GET_CONFIGURATIONS or
            PackageManager.GET_META_DATA or
            PackageManager.GET_SIGNATURES or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    private const val PRIVATE_EXTENSION_EXTENSION = "ext"
    private var trustSignatures = mutableSetOf<String>()

    private fun getPrivateExtensionDir(context: Context) = File(context.filesDir, "exts")

    internal data class ArchiveIdentity(
        val packageName: String,
        val versionCode: Long,
        val signatures: Set<String>,
    )

    private fun getArchiveIdentity(context: Context, file: File): ArchiveIdentity? {
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, PACKAGE_FLAGS)
            ?.takeIf { isPackageAnExtension(it) } ?: return null
        val versionName = info.versionName ?: return null
        val libVersion = info.applicationInfo?.metaData?.getFloat(METADATA_EXTENSION_LIB)
            ?.takeUnless { it == 0.0f }?.toString()?.toDoubleOrNull()
            ?: versionName.substringBeforeLast('.').toDoubleOrNull()
        if (libVersion == null || libVersion !in SUPPORTED_LIB_VERSIONS) return null
        val signatures = getSignatures(info)?.toSet()?.takeUnless { it.isEmpty() } ?: return null
        return ArchiveIdentity(info.packageName, PackageInfoCompat.getLongVersionCode(info), signatures)
    }

    /** Reject wrong package/version, unsigned/incompatible APKs and unsafe signer changes. */
    fun validateDownloadedExtension(
        context: Context,
        file: File,
        expectedPackageName: String,
        expectedVersionCode: Long,
    ): ArchiveIdentity? {
        val identity = getArchiveIdentity(context, file) ?: return null
        if (identity.packageName != expectedPackageName || identity.versionCode != expectedVersionCode) return null
        val current = getExtensionPackageInfoFromPkgName(context, expectedPackageName)
        if (current != null) {
            val oldSignatures = getSignatures(current)?.toSet()?.takeUnless { it.isEmpty() } ?: return null
            if (identity.versionCode < PackageInfoCompat.getLongVersionCode(current) ||
                !identity.signatures.containsAll(oldSignatures)
            ) {
                Timber.e("Extension archive version/signature mismatch for $expectedPackageName")
                return null
            }
        }
        return identity
    }

    fun installedExtensionMatches(context: Context, expected: ArchiveIdentity): Boolean {
        val info = getExtensionPackageInfoFromPkgName(context, expected.packageName) ?: return false
        return PackageInfoCompat.getLongVersionCode(info) == expected.versionCode &&
            getSignatures(info)?.toSet() == expected.signatures
    }

    fun installPrivateExtensionFile(
        context: Context,
        file: File,
    ): Boolean {
        val identity = getArchiveIdentity(context, file) ?: return false
        return installPrivateExtensionFile(context, file, identity)
    }

    internal fun installPrivateExtensionFile(
        context: Context,
        file: File,
        expected: ArchiveIdentity,
    ): Boolean {
        val identity = validateDownloadedExtension(context, file, expected.packageName, expected.versionCode)
        if (identity != expected) return false
        val currentExtension = getExtensionPackageInfoFromPkgName(context, expected.packageName)
        val target = File(getPrivateExtensionDir(context), "${expected.packageName}.$PRIVATE_EXTENSION_EXTENSION")
        if (!AtomicExtensionFile.replace(file, target, verify = { getArchiveIdentity(context, it) == expected })) {
            Timber.e("Failed to atomically replace extension ${expected.packageName}")
            return false
        }
        // A notification failure must never remove a successfully committed APK.
        try {
            if (currentExtension != null) {
                ExtensionInstallReceiver.notifyReplaced(context, expected.packageName)
            } else {
                ExtensionInstallReceiver.notifyAdded(context, expected.packageName)
            }
        } catch (e: Exception) {
            Timber.w(e, "Extension committed; notification failed for ${expected.packageName}")
        }
        return true
    }

    fun uninstallPrivateExtension(
        context: Context,
        pkgName: String,
    ) {
        File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION").delete()
    }

    private fun getExtensionsPackages(context: Context): List<ExtensionInfo> {
        val pkgManager = context.packageManager

        val installedPkgs =
            if (BuildConfig.IS_PREVIEW) {
                emptyList()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pkgManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()))
            } else {
                pkgManager.getInstalledPackages(PACKAGE_FLAGS)
            }

        val sharedExtPkgs =
            installedPkgs
                .asSequence()
                .filter { isPackageAnExtension(it) }
                .map { ExtensionInfo(packageInfo = it, isShared = true) }

        val privateExtPkgs =
            getPrivateExtensionDir(context)
                .listFiles()
                ?.asSequence()
                ?.filter { it.isFile && it.extension == PRIVATE_EXTENSION_EXTENSION }
                ?.mapNotNull {
                    it.setReadOnly()
                    val path = it.absolutePath
                    pkgManager
                        .getPackageArchiveInfo(path, PACKAGE_FLAGS)
                        ?.apply { applicationInfo?.fixBasePaths(path) }
                }?.filter { isPackageAnExtension(it) }
                ?.map { ExtensionInfo(packageInfo = it, isShared = false) }
                ?: emptySequence()

        return (sharedExtPkgs + privateExtPkgs)
            // Remove duplicates. Shared takes priority than private by default
            .distinctBy { it.packageInfo.packageName }
            // Compare version number
            .mapNotNull { sharedPkg ->
                val privatePkg =
                    privateExtPkgs
                        .singleOrNull { it.packageInfo.packageName == sharedPkg.packageInfo.packageName }
                selectExtensionPackage(sharedPkg, privatePkg)
            }.toList()
    }

    /**
     * Return a list of all the installed extensions initialized concurrently.
     *
     * @param context The application context.
     */
    fun loadExtensions(context: Context): List<LoadResult> {
        val extPkgs = getExtensionsPackages(context)
        // Load each extension concurrently and wait for completion
        return runBlocking {
            val trustSigs =
                extPkgs.mapNotNull { extInfo ->
                    val pkgManager = context.packageManager
                    val pkgInfo = extInfo.packageInfo
                    val signatures = getSignatures(pkgInfo) ?: return@mapNotNull null
                    if (isExtensionInstalledByApp(context, pkgInfo.packageName) || isTrusted(pkgInfo, signatures)) {
                        return@mapNotNull signatures.lastOrNull()
                    }
                    return@mapNotNull null
                }
            trustSignatures.addAll(trustSigs)
            val deferred =
                extPkgs.map {
                    async { loadExtension(context, it) }
                }
            deferred.awaitAll()
        }
    }

    suspend fun loadExtensionAsync(context: Context): List<LoadResult> {
        val extPkgs = getExtensionsPackages(context)
        // Load each extension concurrently and wait for completion
        return withIOContext {
            val deferred =
                extPkgs.map {
                    async { loadExtension(context, it) }
                }
            deferred.awaitAll()
        }
    }

    /**
     * Attempts to load an extension from the given package name. It checks if the extension
     * contains the required feature flag before trying to load it.
     */
    fun loadExtensionFromPkgName(
        context: Context,
        pkgName: String,
    ): LoadResult {
        val extensionPackage = getExtensionInfoFromPkgName(context, pkgName)
        if (extensionPackage == null) {
            Timber.e("Extension package is not found ($pkgName)")
            return LoadResult.Error
        }
        return loadExtension(context, extensionPackage)
    }

    fun getExtensionPackageInfoFromPkgName(
        context: Context,
        pkgName: String,
    ): PackageInfo? = getExtensionInfoFromPkgName(context, pkgName)?.packageInfo

    fun isExtensionPrivate(
        context: Context,
        pkgName: String,
    ): Boolean = getExtensionInfoFromPkgName(context, pkgName)?.isShared == false

    fun extensionInstallDate(
        context: Context,
        extension: Extension.Installed,
    ): Long =
        try {
            if (!extension.isShared) {
                val file = ExtensionLoader.privateExtensionFile(context, extension.pkgName)
                val attr = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
                attr.creationTime().toMillis()
            } else {
                context.packageManager.getPackageInfo(extension.pkgName, 0).firstInstallTime
            }
        } catch (e: java.lang.Exception) {
            0
        }

    fun extensionUpdateDate(
        context: Context,
        extension: Extension.Installed,
    ): Long =
        try {
            if (!extension.isShared) {
                ExtensionLoader.privateExtensionFile(context, extension.pkgName).lastModified()
            } else {
                context.packageManager.getPackageInfo(extension.pkgName, 0).lastUpdateTime
            }
        } catch (e: java.lang.Exception) {
            0
        }

    private fun privateExtensionFile(
        context: Context,
        pkgName: String,
    ): File = File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION")

    private fun getExtensionInfoFromPkgName(
        context: Context,
        pkgName: String,
    ): ExtensionInfo? {
        val privateExtensionFile = File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION")
        val privatePkg =
            if (privateExtensionFile.isFile) {
                privateExtensionFile.setReadOnly()
                context.packageManager
                    .getPackageArchiveInfo(privateExtensionFile.absolutePath, PACKAGE_FLAGS)
                    ?.takeIf { isPackageAnExtension(it) }
                    ?.let {
                        it.applicationInfo?.fixBasePaths(privateExtensionFile.absolutePath)
                        ExtensionInfo(
                            packageInfo = it,
                            isShared = false,
                        )
                    }
            } else {
                null
            }

        if (BuildConfig.IS_PREVIEW) return privatePkg
        val sharedPkg =
            try {
                context.packageManager
                    .getPackageInfo(pkgName, PACKAGE_FLAGS)
                    .takeIf { isPackageAnExtension(it) }
                    ?.let {
                        ExtensionInfo(
                            packageInfo = it,
                            isShared = true,
                        )
                    }
            } catch (error: PackageManager.NameNotFoundException) {
                null
            }

        return selectExtensionPackage(sharedPkg, privatePkg)
    }

    fun isExtensionInstalledByApp(
        context: Context,
        pkgName: String,
    ): Boolean =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.packageManager.getInstallSourceInfo(pkgName).installingPackageName
            } else {
                context.packageManager.getInstallerPackageName(pkgName)
            } == BuildConfig.APPLICATION_ID
        } catch (e: java.lang.Exception) {
            false
        }

    /**
     * Loads an extension
     *
     * @param context The application context.
     * @param extensionInfo The extension to load.
     */
    private fun loadExtension(
        context: Context,
        extensionInfo: ExtensionInfo,
    ): LoadResult {
        return try {
            val pkgManager = context.packageManager
            val pkgInfo = extensionInfo.packageInfo
            val appInfo = pkgInfo.applicationInfo ?: return LoadResult.Error
            val pkgName = pkgInfo.packageName

            val metaData = appInfo.metaData
            val extName = metaData?.getString(METADATA_NAME)
                ?: pkgManager.getApplicationLabel(appInfo).toString().substringAfter("Tachiyomi: ")
            val versionName = pkgInfo.versionName
            val versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo)

            if (versionName.isNullOrEmpty()) {
                Timber.w("Missing versionName for extension $extName")
                return LoadResult.Error
            }

            // Validate lib version
            val libVersion = metaData?.getFloat(METADATA_EXTENSION_LIB)
                ?.takeUnless { it == 0.0f }
                ?.toString()
                ?.toDouble()
                ?: versionName.substringBeforeLast('.').toDoubleOrNull()
            if (libVersion == null || libVersion !in SUPPORTED_LIB_VERSIONS) {
                Timber.w(
                    "Lib version is $libVersion, while only version(s) $SUPPORTED_LIB_VERSIONS are supported",
                )
                return LoadResult.Error
            }

            val signatures = getSignatures(pkgInfo)
            if (signatures.isNullOrEmpty()) {
                Timber.w("Package $pkgName isn't signed")
                return LoadResult.Error
            } else if (isExtensionInstalledByApp(context, pkgName)) {
                if (!trustSignatures.contains(signatures.last())) {
                    trustSignatures.add(signatures.last())
                }
            } else if (!isTrusted(pkgInfo, signatures) && signatures.any { !trustSignatures.contains(it) }) {
                val extension =
                    Extension.Untrusted(
                        extName,
                        pkgName,
                        versionName,
                        versionCode,
                        libVersion,
                        signatures.last(),
                    )
                Timber.w("Extension $pkgName isn't trusted")
                return LoadResult.Untrusted(extension)
            }

            val isNsfw = (metaData?.getInt(METADATA_CONTENT_WARNING) ?: 0) > 0 ||
                (metaData?.getInt(METADATA_NSFW) ?: 0) == 1
            if (!loadNsfwSource && isNsfw) {
                Timber.w("NSFW extension $pkgName not allowed")
                return LoadResult.Error
            }

            val classLoader = ChildFirstPathClassLoader(appInfo.sourceDir, parent = context.classLoader)

            val sourceClassString = metaData?.getString(METADATA_SOURCE_CLASS)
            if (sourceClassString.isNullOrBlank()) {
                Timber.w("Extension $pkgName missing $METADATA_SOURCE_CLASS")
                return LoadResult.Error
            }

            val sources =
                sourceClassString
                    .split(";")
                    .map {
                        val sourceClass = it.trim()
                        if (sourceClass.startsWith(".")) {
                            pkgInfo.packageName + sourceClass
                        } else {
                            sourceClass
                        }
                    }.flatMap { sourceClass ->
                        try {
                            val clazz = Class.forName(sourceClass, false, classLoader)
                            val obj = clazz.getDeclaredConstructor().newInstance()
                            when (obj) {
                                is Source -> listOf(obj)
                                is SourceFactory -> {
                                    try {
                                        obj.createSources()
                                    } catch (e: Throwable) {
                                        Timber.e(e, "Error creating sources from factory ${obj.javaClass.name} in $extName")
                                        emptyList()
                                    }
                                }
                                else -> {
                                    Timber.e("Unknown source class type: ${obj.javaClass.name} in $extName")
                                    emptyList()
                                }
                            }
                        } catch (e: Throwable) {
                            Timber.e(e, "Extension load error for class $sourceClass in $extName.")
                            emptyList()
                        }
                    }

            if (sources.isEmpty()) {
                Timber.w("No valid sources found for extension $extName ($pkgName)")
                return LoadResult.Error
            }

            val langs =
                sources
                    .filterIsInstance<CatalogueSource>()
                    .map { it.lang }
                    .toSet()
            val lang =
                when (langs.size) {
                    0 -> ""
                    1 -> langs.first()
                    else -> "all"
                }

            val extension =
                Extension.Installed(
                    name = extName,
                    pkgName = pkgName,
                    versionName = versionName,
                    versionCode = versionCode,
                    libVersion = libVersion,
                    lang = lang,
                    isNsfw = isNsfw,
                    sources = sources,
                    pkgFactory = metaData?.getString(METADATA_SOURCE_FACTORY),
                    icon = appInfo.loadIcon(pkgManager),
                    isShared = extensionInfo.isShared,
                )
            LoadResult.Success(extension)
        } catch (e: Throwable) {
            Timber.e(e, "Failed to load extension ${extensionInfo.packageInfo.packageName}")
            LoadResult.Error
        }
    }


    /**
     * Choose which extension package to use based on version code
     *
     * @param shared extension installed to system
     * @param private extension installed to data directory
     */
    private fun selectExtensionPackage(
        shared: ExtensionInfo?,
        private: ExtensionInfo?,
    ): ExtensionInfo? {
        when {
            private == null && shared != null -> return shared
            shared == null && private != null -> return private
            shared == null && private == null -> return null
        }

        return if (PackageInfoCompat.getLongVersionCode(shared!!.packageInfo) >=
            PackageInfoCompat.getLongVersionCode(private!!.packageInfo)
        ) {
            shared
        } else {
            private
        }
    }

    fun isPackageNameAnExtension(
        packageManager: PackageManager,
        pkgName: String,
    ): Boolean = isPackageAnExtension(packageManager.getPackageInfo(pkgName, PACKAGE_FLAGS))

    /**
     * Returns true if the given package is an extension.
     *
     * @param pkgInfo The package info of the application.
     */
    private fun isPackageAnExtension(pkgInfo: PackageInfo): Boolean = pkgInfo.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }

    /**
     * Returns the signatures of the package or null if it's not signed.
     *
     * @param pkgInfo The package info of the application.
     * @return List SHA256 digest of the signatures
     */
    private fun getSignatures(pkgInfo: PackageInfo): List<String>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo ?: return null
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures
        }?.map { Hash.sha256(it.toByteArray()) }
            ?.toList()

    private fun isTrusted(
        pkgInfo: PackageInfo,
        signatures: List<String>,
    ): Boolean = trustExtension.isTrusted(pkgInfo, signatures.last())

    /**
     * On Android 13+ the ApplicationInfo generated by getPackageArchiveInfo doesn't
     * have sourceDir which breaks assets loading (used for getting icon here).
     */
    private fun ApplicationInfo.fixBasePaths(apkPath: String) {
        if (sourceDir == null) {
            sourceDir = apkPath
        }
        if (publicSourceDir == null) {
            publicSourceDir = apkPath
        }
    }

    private data class ExtensionInfo(
        val packageInfo: PackageInfo,
        val isShared: Boolean,
    )
}
