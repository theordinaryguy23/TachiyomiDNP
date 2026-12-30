"""Paper & Ink v2: Android-native editorial concept, not native screenshots."""
from render_concepts import *
from render_concepts import Canvas as BaseCanvas
import render_concepts as base
L={'surface':'#FCFCFD','text':'#151820','muted':'#555F70','primary':'#284FD0','onprimary':'#FFFFFF','container':'#E2E8FF','oncontainer':'#193DAE','raised':'#F0F2F6','line':'#DDE1E8','nav':'#FCFCFD','status':'#176448','error':'#A83736'}
D={'surface':'#101218','text':'#F4F5F8','muted':'#B1BBCD','primary':'#A9B9FF','onprimary':'#152B87','container':'#253671','oncontainer':'#DCE4FF','raised':'#1C2029','line':'#353D4A','nav':'#101218','status':'#82DAB6','error':'#FFB5AF'}
def font2(sz,bold=False):
    return base.font(sz,bold)
def art(n,w,h):
    # Original, hand-authored vector ink illustrations. Portrait and landscape composition
    # vary per title; seeded halftone, letterpress grain and silhouette contour follow each.
    colors=[('#0E233D','#ACD7EF','#FBDFAC','#465C78'),('#BE4630','#F4DFB1','#23212B','#E98C48'),('#172E3A','#9FBBAA','#F2D49B','#405A5B'),('#E6CFB5','#382D41','#A33368','#F7EEE5'),('#0F4648','#98CCC1','#F0E1D0','#547E85'),('#C2D7DA','#1A3347','#F5F1DB','#6C959D')]
    bg,light,accent,shade=colors[n]; im=Image.new('RGB',(w,h),bg);d=ImageDraw.Draw(im);r=random.Random(70+n)
    P=lambda q:(round(q[0]*w),round(q[1]*h))
    poly=lambda q,c:d.polygon([P(p) for p in q],fill=c)
    line=lambda q,c,wd=.004:d.line([P(p) for p in q],fill=c,width=max(1,round(w*wd)),joint='curve')
    ell=lambda x,y,rx,ry,c:d.ellipse([P((x-rx,y-ry)),P((x+rx,y+ry))],fill=c)
    rect=lambda x,y,ww,hh,c:d.rectangle([P((x,y)),P((x+ww,y+hh))],fill=c)
    # Graphic dimensions and silhouettes, in an editorial series rather than six identical tiles.
    if n==0:
        cx={0:.62,1:.45,3:.64,4:.38}[n]
        cy={0:.46,1:.48,3:.46,4:.48}[n]
        ell(cx-.12,cy-.09,.42,.28,shade)
        for i in range(16):
            xx=i*.075-.06
            line([(xx,.35),(xx+.28,.89)],light,.002)
        # Angled large cropped portrait, original silhouette in dramatic light and ink.
        poly([(cx-.47,1),(cx-.35,.77),(cx-.18,.64),(cx+.13,.62),(cx+.42,.73),(1,1)],accent)
        poly([(cx-.22,.62),(cx-.12,.57),(cx+.05,.56),(cx+.18,.64),(cx+.08,.79),(cx-.11,.74)],light)
        poly([(cx-.18,.39),(cx-.01,.31),(cx+.17,.37),(cx+.23,.46),(cx+.17,.58),(cx+.04,.66),(cx-.09,.62),(cx-.20,.51)],light)
        poly([(cx-.24,.43),(cx-.20,.31),(cx-.06,.25),(cx+.10,.27),(cx+.24,.37),(cx+.24,.53),(cx+.15,.43),(cx+.05,.37),(cx-.02,.48),(cx-.12,.43),(cx-.17,.56)],bg)
        for k in range(9):line([(cx-.17+k*.033,.34),(cx-.07+k*.03,.29),(cx+.07+k*.019,.34)],shade,.005)
        line([(cx-.12,.49),(cx-.07,.48),(cx-.02,.49)],bg,.008)
        line([(cx+.07,.49),(cx+.12,.48),(cx+.17,.50)],bg,.008)
        line([(cx+.02,.51),(cx-.005,.55),(cx+.035,.56)],shade,.006)
        line([(cx-.015,.59),(cx+.07,.59)],bg,.005)
        poly([(cx-.19,.65),(cx-.03,.75),(cx+.17,.65),(cx+.38,.80),(cx+.48,1),(cx-.45,1),(cx-.33,.79)],bg)
        line([(cx-.20,.66),(cx-.08,.81),(cx-.01,.76),(cx+.06,1)],shade,.012)
        line([(cx+.18,.66),(cx+.05,.80),(cx+.23,.87)],shade,.012)
        if n==1:
            for i in range(6):ell(.09+i*.17,.22+(i%2)*.06,.035,.05,accent)
        if n==4:
            for i in range(30):
                x=r.random();y=r.uniform(.29,.86);line([(x,y),(x-.05,y+.1)],accent,.003)
    elif n==1:
        # Lantern alley with stepped eaves, perspective and warm circular forms.
        for side in (0,1):
            for j in range(5):
                a=.13+j*.068
                x=a if side==0 else 1-a
                dx=1 if side==0 else -1
                poly([(x,.36+j*.045),(x+dx*.12,.43+j*.04),(x+dx*.10,.88-j*.023),(x,.98-j*.03)],shade if j%2 else light)
                line([(x,.43+j*.045),(x+dx*.13,.50+j*.04)],bg,.012)
                line([(x,.6+j*.025),(x+dx*.1,.64+j*.026)],bg,.006)
        poly([(.07,1),(.46,.61),(.54,.61),(.93,1)],accent)
        for i in range(5):
            yy=.27+i*.10;rr=.12-i*.017
            ell(.48+(i%2)*.08,yy,rr,rr*.64,light)
            line([(.48+(i%2)*.08,yy-rr*.66),(.48+(i%2)*.08,yy+rr*.66)],shade,.006)
        ell(.53,.72,.05,.035,bg)
        poly([(.48,.75),(.58,.75),(.64,.94),(.43,.94)],bg)
    elif n==3:
        # Folded paper cranes silhouetted across a moon, no duplicated face.
        ell(.64,.57,.42,.31,light)
        for j,(cx,cy,z) in enumerate([(.30,.48,.85),(.65,.68,1.0),(.36,.85,.65)]):
            pp=lambda pts:[(cx+x*z,cy+y*z) for x,y in pts]
            poly(pp([(-.30,-.13),(-.04,-.025),(.14,-.17),(.11,.03),(.27,.08),(.02,.14),(-.15,.08)]),accent if j%2 else shade)
            poly(pp([(-.30,-.13),(-.04,-.025),(.02,.14),(-.16,.08)]),bg)
            poly(pp([(.14,-.17),(.11,.03),(.27,.08),(.17,.025)]),shade)
            line(pp([(-.04,-.025),(.11,.03),(.02,.14)]),light,.006)
        for j in range(10):line([(.06+j*.095,.31),(.02+j*.10,.95)],shade,.002)
    elif n==4:
        # Rain-slick avenue and umbrella, dramatically cropped against vertical reflections.
        for j in range(10):
            x=j*.115-.04;hh=r.uniform(.21,.45)
            rect(x,.73-hh,.08,hh,shade if j%2 else bg)
            for k in range(4):rect(x+.024,.75-hh+k*.032,.019,.016,light)
        poly([(0,1),(.36,.69),(.67,.69),(1,1)],shade)
        for j in range(11):line([(j*.095,1),(.50+(j-5)*.016,.70)],light,.004)
        ell(.52,.53,.36,.17,accent);rect(.10,.53,.82,.15,bg)
        line([(.52,.52),(.52,.84)],accent,.014)
        ell(.56,.65,.046,.035,light)
        poly([(.49,.69),(.61,.69),(.72,.91),(.38,.91)],light)
        for j in range(43):
            x=r.random();y=r.uniform(.27,.90);line([(x,y),(x-.06,y+.1)],accent,.002)
    elif n==2:
        ell(.58,.48,.43,.30,light);ell(.69,.42,.36,.26,bg)
        for k in range(22):ell(r.random(),r.uniform(.23,.9),.006,.004,accent)
        poly([(.14,1),(.36,.72),(.49,.67),(.65,.72),(.84,1)],shade)
        ell(.50,.64,.095,.065,accent)
        poly([(.41,.64),(.46,.60),(.53,.60),(.57,.64),(.54,.68),(.43,.68)],bg)
        line([(.12,.69),(.82,.26)],accent,.012)
        line([(.21,.75),(.90,.34)],light,.007)
    else:
        for j in range(4):
            xx=j*.29-.11
            poly([(xx,.8),(xx+.18,.35+j*.04),(xx+.39,.79)],shade)
        poly([(0,.84),(.42,.64),(1,.77),(1,1),(0,1)],light)
        poly([(.28,1),(.56,.68),(.7,.68),(.92,1)],accent)
        for j in range(6):line([(.33+j*.09,1),(.58+j*.02,.68)],shade,.008)
        ell(.20,.38,.11,.07,accent)
    # Small print/halftone dots avoid uniform flat vector appearance.
    for i in range(1600):
        x=r.randrange(w);y=r.randrange(h)
        if r.random()<.3: d.point((x,y),fill=shade if i%2 else light)
    # Cover titles in bold condensed type integrated into the art; no fake publisher marks.
    title=[['THE BLUE','HOUR'],['LANTERN','DISTRICT'],['QUIET','ORBIT'],['PAPER','MOONS'],['AFTER','THE RAIN'],['NORTHBOUND']][n]
    p=font_root/'barlow-condensed'/'BarlowCondensed_700Bold.ttf'
    if not p.exists():p=font_root/'roboto'/'Roboto_700Bold.ttf'
    f=ImageFont.truetype(str(p),max(10,int(w*.20 if n!=5 else w*.145)))
    ink=light if n not in (1,3,5) else bg if n==3 else accent if n==1 else light
    ink='#302A38' if n==3 else '#1A3347' if n==5 else ink
    for j,l in enumerate(title):
        d.text(P((.06,.018+j*.105)),l,fill=ink,font=f,stroke_width=0)
    return im

class C(BaseCanvas):
    def cover(self,x,y,w,h,k):
        im=art(k,round(w*S),round(h*S));mask=Image.new('L',im.size)
        ImageDraw.Draw(mask).rounded_rectangle((0,0,im.width-1,im.height-1),radius=4*S,fill=255)
        self.img.paste(im,self.p(x,y),mask)
    def top2(self,title,icons=('search','more')):
        self.status();self.txt(16,37,title,30,bold=True)
        for i,ic in enumerate(reversed(icons)):self.icon(352-i*48,55,ic)
    def nav2(self,active):
        self.rect(0,764,390,80,self.t['nav']);self.rule(764,x=0,w=390)
        for x,label,ic in ((65,'Library','library'),(195,'Activity','activity'),(325,'Browse','browse')):
            on=label==active
            if on:self.rect(x-28,773,56,30,self.t['container'],15)
            self.icon(x,788,ic,self.t['oncontainer'] if on else self.t['muted'],23,fill=on)
            self.txt(x,809,label,12,self.t['text'] if on else self.t['muted'],on,anchor='ma')
        self.rect(145,838,100,4,self.t['text'],2)
    def tabs2(self,y,labels,active):
        w=358/len(labels)
        for i,label in enumerate(labels):
            xx=16+i*w; self.txt(xx+w/2,y+22,label,14,self.t['primary'] if i==active else self.t['muted'],i==active,'mm')
            if i==active:self.rect(xx+16,y+43,w-32,3,self.t['primary'],1.5)
        self.rule(y+46,x=0,w=390)
    def chip2(self,x,y,text,sel=False):
        w=max(54,self.measure(text,12,sel)+22)
        self.rect(x,y,w,30,self.t['container'] if sel else self.t['surface'],8,None if sel else self.t['line'])
        self.txt(x+w/2,y+15,text,12,self.t['oncontainer'] if sel else self.t['muted'],sel,'mm')
        return w
def lib(c):
    t=c.t; c.top2('Library');c.tabs2(82,['All','Weekly','Favorites'],0)
    # Compact resume row; 48dp play affordance and explicit progress.
    c.cover(16,145,63,90,0);c.txt(93,143,'Continue reading',12,t['muted'],True)
    c.txt(93,165,'The Blue Hour',19,bold=True);c.txt(93,191,'Ch. 12 · 8/20 pages',13,t['muted'])
    c.progress(93,217,206,.4,3);c.circle(350,191,24,t['primary']);c.icon(350,191,'play',t['onprimary'],19);c.rule(251)
    x=16
    for lab in ['Reading','Unread','Downloaded','Completed']: x+=c.chip2(x,265,lab)+6
    c.txt(16,317,'6 titles',15,bold=True);c.icon(304,325,'sort',t['muted']);c.icon(352,325,'grid',t['muted'])
    for i in range(6):
        x=16+122*(i%3);y=347+200*(i//3)
        c.cover(x,y,114,158,i);c.fit(x,y+164,TITLES[i],13,114,bold=True)
        if i in (0,1,4):c.txt(x,y+182,{0:'3 unread',1:'New chapter',4:'2 unread'}[i],11,t['primary'],True)
        else:c.txt(x,y+182,{2:'Complete',3:'Read',5:'Read'}[i],11,t['muted'])
    c.nav2('Library')
def detail2(c):
    t=c.t;c.status();c.icon(32,56,'back');c.icon(304,56,'bookmark',t['primary'],22,True);c.icon(352,56,'more')
    c.cover(16,83,140,201,0);c.txt(174,85,'The Blue',28,bold=True);c.txt(174,119,'Hour',28,bold=True)
    c.txt(174,164,'Nara Ito',15,t['muted']);c.txt(174,193,'Local collection',13,t['muted']);c.circle(179,223,4,t['status']);c.txt(190,216,'Ongoing',13,t['status'],True)
    c.txt(174,245,'24 chapters',13,t['muted']);c.txt(174,266,'3 unread',12,t['primary'],True)
    c.button(16,300,298,48,'Resume chapter 12','play');c.icon(351,324,'down',t['primary'])
    c.txt(16,364,'About',18,bold=True)
    c.wrap(16,390,'A late-night train brings two strangers together as the city slips into the blue hour.',14,358,t['muted'],leading=18,max_lines=2)
    c.txt(16,435,'Slice of life  ·  Mystery',13,t['muted']);c.txt(374,435,'More',13,t['primary'],True,'ra')
    c.rule(464);c.txt(16,480,'Chapters',23,bold=True);c.icon(304,492,'filter');c.icon(352,492,'sort')
    for i,(title,meta,done) in enumerate([('Chapter 14','Dec 29 · New',False),('Chapter 13','Dec 26 · Unread',True),('Chapter 12','Dec 21 · Page 8/20',True),('Chapter 11','Dec 18 · Read',True),('Chapter 10','Dec 12 · Read',True)]):
        y=522+i*61
        if i==2:c.rect(0,y-3,390,60,t['container']);c.rect(0,y-3,3,60,t['primary'])
        c.txt(16,y,title,15,bold=i<3);c.txt(16,y+24,meta,12,t['muted']);c.icon(350,y+20,'done' if done else 'down',t['primary'] if done else t['muted']);c.rule(y+57)
    c.rect(145,838,100,4,t['text'],2)
def reader2(c):
    t=c.t;c.status();c.icon(32,57,'back');c.txt(57,41,'The Blue Hour',15,bold=True);c.txt(57,62,'Chapter 12',12,t['muted'])
    c.icon(304,57,'bookmark');c.icon(352,57,'settings')
    # Full bleed original comic page; chrome hugs edge and hides on tap in native proposal.
    p=Image.new('RGB',(390*S,563*S),'#FCFCFB');base.manga_page(BaseCanvas(p),0,0,390,563)
    c.img.paste(p,c.p(0,116))
    c.rect(0,713,390,131,t['surface'])
    c.txt(16,726,'8 / 20',16,bold=True);c.txt(374,729,'40%',12,t['muted'],False,'ra')
    c.progress(18,757,354,.4,3);c.circle(160,758.5,6,t['primary'])
    c.icon(41,796,'prev',t['text']);c.icon(113,796,'list',t['text']);c.txt(195,796,'Chapters',14,t['text'],True,anchor='mm');c.icon(350,796,'next',t['text'])
    c.rect(145,838,100,4,t['text'],2)
def activity2(c):
    t=c.t;c.top2('Activity',('more',));c.tabs2(82,['Updates','History','Downloads'],2)
    c.txt(16,147,'Downloads',23,bold=True);c.txt(374,153,'Pause all',13,t['primary'],True,'ra')
    c.txt(16,181,'1 active · 2 queued',13,t['muted'])
    c.cover(16,212,58,80,1);c.txt(88,211,'Lantern District',16,bold=True);c.txt(88,235,'Chapter 9',13,t['muted']);c.txt(88,260,'18 / 28 pages',12,t['muted']);c.icon(350,241,'pause',t['primary']);c.txt(374,263,'64%',12,t['primary'],True,'ra');c.progress(88,281,286,.64,4);c.rule(307)
    q=[(0,'The Blue Hour','Chapter 14','Queued'),(4,'After the Rain','Chapter 5','Queued')]
    for i,(k,a,b,state) in enumerate(q):
        y=321+i*85;c.cover(16,y,48,66,k);c.txt(79,y,a,15,bold=True);c.txt(79,y+22,b,13,t['muted']);c.txt(79,y+42,state,12,t['muted']);c.icon(350,y+33,'close',t['muted']);c.rule(y+76)
    c.txt(16,506,'Needs attention',18,bold=True);c.cover(16,540,48,66,3);c.txt(79,542,'Paper Moons',15,bold=True);c.txt(79,564,'Chapter 16',13,t['muted']);c.txt(79,585,'Connection timed out',12,t['error']);c.icon(352,568,'retry',t['primary']);c.rule(618)
    c.txt(16,640,'Completed',18,bold=True);c.cover(16,676,48,66,2);c.txt(79,676,'A Quiet Orbit',15,bold=True);c.txt(79,699,'Chapter 8',13,t['muted']);c.txt(79,720,'Saved offline',12,t['status']);c.icon(350,707,'done',t['status'])
    c.nav2('Activity')
def browse2(c):
    t=c.t;c.top2('Browse',('more',));c.rect(16,83,358,48,t['raised'],24);c.icon(42,107,'search',t['muted']);c.txt(67,100,'Search all sources',15,t['muted'])
    c.txt(16,150,'Sources',22,bold=True);c.txt(374,156,'Manage',13,t['primary'],True,'ra')
    c.txt(16,190,'PINNED',11,t['muted'],True)
    for i,(a,b,st,icon) in enumerate([('Local collection','On this device','Available','library'),('Sora Library','English','Healthy','globe'),('Nusa Shelf','Indonesian','Sign-in needed','globe')]):
        y=216+i*81;c.rect(16,y+9,44,44,t['raised'],8);c.icon(38,y+31,icon,t['text']);c.txt(74,y+4,a,16,bold=True);c.txt(74,y+28,b,13,t['muted']);c.circle(78,y+53,3,t['error'] if i==2 else t['status']);c.txt(87,y+46,st,12,t['error'] if i==2 else t['status'],True);c.icon(352,y+31,'chev',t['muted']);c.rule(y+73)
    c.txt(16,468,'Manage sources',20,bold=True)
    for i,(a,b,icon) in enumerate([('Extensions','Install and update','extension'),('Source health','1 source needs attention','health'),('Migration','Move manga between sources','migrate')]):
        y=507+i*74;c.icon(34,y+23,icon,t['primary']);c.txt(62,y+4,a,15,bold=True);c.txt(62,y+28,b,13,t['muted']);c.icon(352,y+24,'chev',t['muted']);c.rule(y+65)
    c.nav2('Browse')
def sheet2(name,no,heading,sub,frames,labels):
    W,H=1318,1040;im=Image.new('RGB',(W*S,H*S),'#E9ECF1');c=BaseCanvas(im,theme=L)
    c.txt(29,24,'TACHIYOMIDNP  /  2.0',12,L['primary'],True);c.txt(29,51,heading,35,L['text'],True);c.txt(29,99,sub,15,L['muted']);c.txt(W-29,28,no,15,L['muted'],True,'ra')
    for i,(fn,theme) in enumerate(frames):
        x=30+434*i;y=137;outer=BaseCanvas(im,(x-3,y-3),L);outer.rect(0,0,396,850,'#272C35',24)
        inner=Image.new('RGB',(390*S,844*S),theme['surface']);fn(C(inner,theme=theme));place(im,inner,(x,y))
        c.txt(x,994,labels[i],15,L['text'],True)
    c.txt(W-29,1018,'CONCEPT R2  •  fictional titles & original art  •  390 × 844 dp',11,L['muted'],False,'ra')
    im.save(OUT/name,optimize=True)
if __name__=='__main__':
    sheet2('paper-ink-r2-reading.png','01 / 02','Your library. Not a dashboard.','Contemporary Android reading system — compact navigation, sharp composition, cover-first.',[(lib,L),(detail2,L),(reader2,D)],['01  Library','02  Manga details','03  Reader'])
    sheet2('paper-ink-r2-activity.png','02 / 02','Everything in its place.','Actionable states, familiar source tools, and a dark mode that respects the artwork.',[(activity2,L),(browse2,L),(lib,D)],['04  Activity','05  Browse','06  Library · Dark'])
