package eu.kanade.tachiyomi.ui.extension

import android.content.pm.PackageInstaller
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.extension.ExtensionInstallerJob
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.model.InstalledExtensionsOrder
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.ui.migration.BaseMigrationPresenter
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.system.withUIContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

typealias ExtensionTuple =
    Triple<List<Extension.Installed>, List<Extension.Untrusted>, List<Extension.Available>>
typealias ExtensionIntallInfo = Pair<InstallStep, PackageInstaller.SessionInfo?>

/**
 * Presenter of [ExtensionBottomSheet].
 */
class ExtensionBottomPresenter : BaseMigrationPresenter<ExtensionBottomSheet>() {
    private var extensions = emptyList<ExtensionItem>()

    private val currentDownloads = ConcurrentHashMap<String, ExtensionIntallInfo>()

    private var firstLoad = true

    override fun onCreate() {
        super.onCreate()
        presenterScope.launch {
            val extensionJob =
                async {
                    extensionManager.findAvailableExtensions()
                    extensions =
                        toItems(
                            Triple(
                                extensionManager.installedExtensionsFlow.value,
                                extensionManager.untrustedExtensionsFlow.value,
                                extensionManager.availableExtensionsFlow.value,
                            ),
                        )
                    withContext(Dispatchers.Main) { view?.setExtensions(extensions, false) }
                }
            val migrationJob = async { firstTimeMigration() }
            listOf(migrationJob, extensionJob).awaitAll()
        }
        presenterScope.launch {
            extensionManager.downloadSharedFlow
                .collect {
                    val shouldRebuild =
                        applyFlowEventToDownloads(
                            eventKey = it.first,
                            installInfo = it.second,
                            currentDownloads = currentDownloads,
                            getInstallInfo = extensionManager::getInstallInfo,
                        )
                    if (shouldRebuild) {
                        extensions =
                            toItems(
                                Triple(
                                    extensionManager.installedExtensionsFlow.value,
                                    extensionManager.untrustedExtensionsFlow.value,
                                    extensionManager.availableExtensionsFlow.value,
                                ),
                            )
                        withUIContext { view?.setExtensions(extensions) }
                        return@collect
                    }
                    val extension =
                        extensions.find { item ->
                            it.first == item.extension.pkgName
                        } ?: return@collect
                    val item = updateInstallStep(extension.extension, it.second.first, it.second.second)
                    if (item != null) {
                        withUIContext { view?.downloadUpdate(item) }
                    }
                }
        }
    }

    fun refreshExtensions() {
        presenterScope.launch {
            extensions =
                toItems(
                    Triple(
                        extensionManager.installedExtensionsFlow.value,
                        extensionManager.untrustedExtensionsFlow.value,
                        extensionManager.availableExtensionsFlow.value,
                    ),
                )
            withContext(Dispatchers.Main) { view?.setExtensions(extensions, false) }
        }
    }

    @Synchronized
    private fun toItems(tuple: ExtensionTuple): List<ExtensionItem> {
        val context = view?.context ?: return emptyList()
        val activeLangs = preferences.enabledLanguages().get()
        val showNsfwSources = preferences.showNsfwSources().get()

        val (installed, untrusted, available) = tuple

        val items = mutableListOf<ExtensionItem>()

        if (firstLoad) {
            val listOfExtensions = installed + untrusted + available
            listOfExtensions.forEach {
                val installInfo = extensionManager.getInstallInfo(it.pkgName) ?: return@forEach
                currentDownloads.putIfAbsent(it.pkgName, installInfo)
            }
            firstLoad = false
        }

        val updatesSorted = installed.filter { it.hasUpdate && (showNsfwSources || !it.isNsfw) }.sortedBy { it.name }
        val sortOrder = InstalledExtensionsOrder.fromPreference(preferences)
        val installedSorted =
            installed
                .filter { !it.hasUpdate && (showNsfwSources || !it.isNsfw) }
                .sortedWith(
                    compareBy(
                        { !it.isObsolete },
                        {
                            when (sortOrder) {
                                InstalledExtensionsOrder.Name -> it.name
                                InstalledExtensionsOrder.RecentlyUpdated ->
                                    Long.MAX_VALUE -
                                        ExtensionLoader.extensionUpdateDate(context, it)
                                InstalledExtensionsOrder.RecentlyInstalled ->
                                    Long.MAX_VALUE -
                                        ExtensionLoader.extensionInstallDate(context, it)
                                InstalledExtensionsOrder.Language -> it.lang
                            }
                        },
                        { it.name },
                    ),
                )
        val untrustedSorted = untrusted.sortedBy { it.name }
        val availableSorted =
            available
                // Filter out already installed extensions and disabled languages
                .filter { avail ->
                    installed.none { it.pkgName == avail.pkgName } &&
                        untrusted.none { it.pkgName == avail.pkgName } &&
                        (avail.lang in activeLangs) &&
                        (showNsfwSources || !avail.isNsfw)
                }.sortedBy { it.name }

        if (updatesSorted.isNotEmpty()) {
            val header =
                ExtensionGroupItem(
                    context.resources.getQuantityString(
                        R.plurals._updates_pending,
                        updatesSorted.size,
                        updatesSorted.size,
                    ),
                    updatesSorted.size,
                    canUpdateAll(updatesSorted, currentDownloads),
                )
            items +=
                updatesSorted.map { extension ->
                    ExtensionItem(extension, header, currentDownloads[extension.pkgName])
                }
        }
        if (installedSorted.isNotEmpty() || untrustedSorted.isNotEmpty()) {
            val header =
                ExtensionGroupItem(
                    context.getString(R.string.installed),
                    installedSorted.size + untrustedSorted.size,
                    installedSorting = preferences.installedExtensionsOrder().get(),
                )
            items +=
                installedSorted.map { extension ->
                    ExtensionItem(extension, header, currentDownloads[extension.pkgName])
                }
            items +=
                untrustedSorted.map { extension ->
                    ExtensionItem(extension, header)
                }
        }
        if (availableSorted.isNotEmpty()) {
            val availableGroupedByLang =
                availableSorted
                    .groupBy { LocaleHelper.getSourceDisplayName(it.lang, context) }
                    .toSortedMap()

            availableGroupedByLang
                .forEach {
                    val header = ExtensionGroupItem(it.key, it.value.size)
                    items +=
                        it.value.map { extension ->
                            ExtensionItem(extension, header, currentDownloads[extension.pkgName])
                        }
                }
        }

        this.extensions = items
        return items
    }

    fun getExtensionUpdateCount(): Int = preferences.extensionUpdatesCount().get()

    @Synchronized
    private fun updateInstallStep(
        extension: Extension,
        state: InstallStep?,
        session: PackageInstaller.SessionInfo?,
    ): ExtensionItem? {
        val extensions = extensions.toMutableList()
        val position = extensions.indexOfFirst { it.extension.pkgName == extension.pkgName }

        return if (position != -1) {
            val item =
                extensions[position].copy(
                    installStep = state,
                    session = session,
                )
            extensions[position] = item

            this.extensions = extensions
            item
        } else {
            null
        }
    }

    fun cancelExtensionInstall(extItem: ExtensionItem) {
        val sessionId = extItem.session?.sessionId ?: return
        extensionManager.cancelInstallation(sessionId)
    }

    fun installExtension(extension: Extension.Available) {
        presenterScope.launch {
            extensionManager
                .installExtension(
                    ExtensionManager.ExtensionInfo(extension),
                    presenterScope,
                ).collect {
                    when (it.first) {
                        InstallStep.Installed, InstallStep.Done -> {
                            currentDownloads.remove(extension.pkgName)
                        }
                        else -> {
                            currentDownloads[extension.pkgName] = it
                        }
                    }
                    val item = updateInstallStep(extension, it.first, it.second)
                    if (item != null) {
                        withUIContext { view?.downloadUpdate(item) }
                    }
                }
        }
    }

    fun updateExtension(extension: Extension.Installed) {
        val availableExt =
            extensionManager.availableExtensionsFlow.value.find { it.pkgName == extension.pkgName } ?: return
        installExtension(availableExt)
    }

    fun updateExtensions(extensions: List<Extension.Installed>) {
        if (extensions.isEmpty()) return
        val context = view?.context ?: return
        val availableExtensions = extensionManager.availableExtensionsFlow.value
        val matchedPairs =
            extensions.mapNotNull { installed ->
                val available = availableExtensions.find { it.pkgName == installed.pkgName } ?: return@mapNotNull null
                installed to available
            }
        if (matchedPairs.isEmpty()) return

        matchedPairs.forEach { (installed, _) ->
            currentDownloads[installed.pkgName] = InstallStep.Pending to null
            val item = updateInstallStep(installed, InstallStep.Pending, null) ?: return@forEach
            view?.downloadUpdate(item)
        }
        ExtensionInstallerJob.start(
            context,
            matchedPairs.map { it.second },
        )
    }

    fun uninstallExtension(pkgName: String) {
        extensionManager.uninstallExtension(pkgName)
    }

    fun findAvailableExtensions() {
        presenterScope.launch {
            extensionManager.findAvailableExtensions()
        }
    }

    fun trustExtension(
        pkgName: String,
        versionCode: Long,
        signatureHash: String,
    ) {
        extensionManager.trust(pkgName, versionCode, signatureHash)
    }

    companion object {
        /**
         * Applies a lifecycle event from [ExtensionManager.downloadSharedFlow] to [currentDownloads].
         *
         * Returns `true` when the full extension list should be rebuilt via [toItems].
         */
        internal fun applyFlowEventToDownloads(
            eventKey: String,
            installInfo: ExtensionIntallInfo,
            currentDownloads: MutableMap<String, ExtensionIntallInfo>,
            getInstallInfo: (String) -> ExtensionIntallInfo?,
        ): Boolean {
            if (eventKey.startsWith("Finished/Available/")) {
                return true
            }
            if (eventKey.startsWith("Finished/")) {
                val finishedPkg = eventKey.removePrefix("Finished/")
                currentDownloads.remove(finishedPkg)
                return true
            }
            if (eventKey == "Finished") {
                val keys = currentDownloads.keys.toList()
                for (pkgName in keys) {
                    val existing = currentDownloads[pkgName]
                    if (existing?.first == InstallStep.Error) {
                        continue
                    }
                    val active = getInstallInfo(pkgName)
                    if (active != null) {
                        currentDownloads[pkgName] = active
                    } else {
                        currentDownloads.remove(pkgName)
                    }
                }
                return true
            }
            if (eventKey.startsWith("Uninstalled/")) {
                val uninstalledPkg = eventKey.removePrefix("Uninstalled/")
                currentDownloads.remove(uninstalledPkg)
                return true
            }

            when (installInfo.first) {
                InstallStep.Installed, InstallStep.Done -> {
                    currentDownloads.remove(eventKey)
                }
                else -> {
                    currentDownloads[eventKey] = installInfo
                }
            }
            return false
        }

        internal fun canUpdateAll(
            updates: List<Extension.Installed>,
            currentDownloads: Map<String, ExtensionIntallInfo>,
        ): Boolean =
            updates.any { ext ->
                val step = currentDownloads[ext.pkgName]?.first
                step == null || step == InstallStep.Error
            }
    }
}

