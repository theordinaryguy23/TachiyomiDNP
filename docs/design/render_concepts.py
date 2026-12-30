from PIL import Image, ImageDraw, ImageFont, ImageFilter
from pathlib import Path
import math, random, os
S=3
OUT=Path(os.environ.get("PAPER_INK_OUT",Path(__file__).parent))
OUT.mkdir(parents=True,exist_ok=True)
font_root=Path(os.environ.get("PAPER_INK_FONTS","/usr/share/fonts/truetype/artifacts"))
def font(sz,bold=False,serif=False):
    fam="playfair-display" if serif else "roboto"
    name=("PlayfairDisplay" if serif else "Roboto")+("_700Bold.ttf" if bold else "_400Regular.ttf")
    p=font_root/fam/name
    if not p.is_file():
        p=Path("/usr/share/fonts/truetype/dejavu")/("DejaVuSerif" if serif else "DejaVuSans")
        p=Path(str(p)+("-Bold.ttf" if bold else ".ttf"))
    return ImageFont.truetype(str(p),round(sz*S))
LIGHT={'surface':'#F7F5F0','text':'#202124','muted':'#535962','primary':'#315F91','onprimary':'#FFFFFF','container':'#D9E8F9','oncontainer':'#203F60','raised':'#EFEBE3','line':'#D8D5CE','nav':'#F1EEE7','status':'#365F46','error':'#9E3C2E'}
DARK={'surface':'#14161A','text':'#ECECF0','muted':'#B2B8C2','primary':'#9FC6F6','onprimary':'#143252','container':'#223D58','oncontainer':'#D9E8FA','raised':'#20242B','line':'#383D45','nav':'#202329','status':'#A8D5AF','error':'#FFB4A6'}
class Canvas:
    def __init__(self,img,offset=(0,0),theme=LIGHT):
        self.img=img; self.d=ImageDraw.Draw(img); self.ox,self.oy=offset; self.t=theme
    def p(self,x,y): return (round((x+self.ox)*S),round((y+self.oy)*S))
    def box(self,x,y,w,h): return (*self.p(x,y),*self.p(x+w,y+h))
    def rect(self,x,y,w,h,fill,r=0,outline=None,width=1):
        if r: self.d.rounded_rectangle(self.box(x,y,w,h),radius=round(r*S),fill=fill,outline=outline,width=round(width*S))
        else: self.d.rectangle(self.box(x,y,w,h),fill=fill,outline=outline,width=round(width*S))
    def circle(self,x,y,r,fill,outline=None,width=1):
        self.d.ellipse(self.box(x-r,y-r,2*r,2*r),fill=fill,outline=outline,width=round(width*S))
    def line(self,pts,c=None,w=1):
        self.d.line([self.p(*p) for p in pts],fill=c or self.t['text'],width=round(w*S),joint='curve')
    def poly(self,pts,fill,outline=None): self.d.polygon([self.p(*p) for p in pts],fill=fill,outline=outline)
    def txt(self,x,y,txt,sz=14,c=None,bold=False,anchor='la',serif=False):
        self.d.text(self.p(x,y),txt,font=font(sz,bold,serif),fill=c or self.t['text'],anchor=anchor)
    def measure(self,txt,sz=14,bold=False,serif=False):
        return self.d.textlength(txt,font=font(sz,bold,serif))/S
    def fit(self,x,y,txt,sz,maxw,**kw):
        while self.measure(txt,sz,kw.get('bold',False),kw.get('serif',False))>maxw and sz>9: sz-=.5
        self.txt(x,y,txt,sz,**kw)
    def wrap(self,x,y,txt,sz,maxw,c=None,bold=False,leading=None,max_lines=None):
        lines=[]; line=''
        for word in txt.split():
            trial=(line+' '+word).strip()
            if line and self.measure(trial,sz,bold)>maxw:
                lines.append(line); line=word
            else: line=trial
        if line: lines.append(line)
        if max_lines and len(lines)>max_lines:
            lines=lines[:max_lines]
            while self.measure(lines[-1]+'…',sz,bold)>maxw: lines[-1]=lines[-1][:-1]
            lines[-1]+='…'
        for n,l in enumerate(lines): self.txt(x,y+n*(leading or sz*1.32),l,sz,c,bold)
        return len(lines)
    def icon(self,x,y,name,c=None,sz=22,fill=False):
        c=c or self.t['text']; z=sz/24
        P=lambda pts:[(x+a*z,y+b*z) for a,b in pts]
        L=lambda pts:self.line(P(pts),c,1.9*z)
        if name=='search':
            self.circle(x-2*z,y-2*z,6*z,None,c,1.9*z); L([(3,3),(9,9)])
        elif name=='back': L([(8,0),(-8,0),(-1,-7)]); L([(-8,0),(-1,7)])
        elif name=='more':
            for a in [-6,0,6]: self.circle(x,y+a*z,1.7*z,c)
        elif name=='library':
            if fill: self.rect(x-8*z,y-9*z,5.5*z,18*z,c,1); self.rect(x-1*z,y-9*z,5*z,18*z,c,1); self.poly(P([(5,-7),(8,-8),(11,8),(8,9)]),c)
            else: L([(-8,-9),(-3,-9),(-3,9),(-8,9),(-8,-9)]); L([(-1,-9),(4,-9),(4,9),(-1,9),(-1,-9)]); L([(6,-8),(9,-9),(12,8),(9,9),(6,-8)])
        elif name=='activity':
            L([(-9,-8),(-9,8),(10,8)]); L([(-7,1),(-3,1),(-1,-6),(3,5),(6,-1),(10,-1)])
        elif name=='browse':
            self.circle(x,y,9*z,None,c,1.8*z)
            self.poly(P([(4,-5),(1,2),(-5,5),(-2,-2)]),c); self.circle(x,y,1*z,self.t['surface'])
        elif name=='grid':
            for a in [-8,1]:
                for b in [-8,1]: self.rect(x+a*z,y+b*z,7*z,7*z,None,1,c,1.6*z)
        elif name=='list':
            for b in [-6,0,6]: self.circle(x-8*z,y+b*z,1.7*z,c); L([(-4,b),(9,b)])
        elif name=='filter':
            L([(-9,-6),(9,-6)]); L([(-7,0),(7,0)]); L([(-4,6),(4,6)])
        elif name=='down': L([(0,-8),(0,5),(-6,-1)]); L([(0,5),(6,-1)]); L([(-8,9),(8,9)])
        elif name=='done': L([(-7,0),(-2,5),(8,-6)])
        elif name=='close': L([(-7,-7),(7,7)]);L([(-7,7),(7,-7)])
        elif name=='chev': L([(-3,-7),(4,0),(-3,7)])
        elif name=='prev': self.poly(P([(5,-7),(-6,0),(5,7)]),c)
        elif name=='next' or name=='play': self.poly(P([(-5,-8),(7,0),(-5,8)]),c)
        elif name=='bookmark':
            pp=P([(-6,-9),(6,-9),(6,9),(0,5),(-6,9),(-6,-9)])
            if fill:self.poly(pp,c)
            else:self.line(pp,c,1.8*z)
        elif name=='settings':
            self.circle(x,y,5*z,None,c,1.8*z); self.circle(x,y,1.8*z,c)
            for a in range(0,360,45):
                v=math.radians(a);L([(6*math.cos(v),6*math.sin(v)),(9*math.cos(v),9*math.sin(v))])
        elif name=='heart':
            self.circle(x-4*z,y-3*z,5*z,None,c,1.7*z);self.circle(x+4*z,y-3*z,5*z,None,c,1.7*z);self.poly(P([(-9,0),(0,9),(9,0),(0,-5)]),c)
        elif name=='pause':
            self.rect(x-5*z,y-7*z,3*z,14*z,c,1);self.rect(x+2*z,y-7*z,3*z,14*z,c,1)
        elif name=='retry':
            self.d.arc(self.box(x-8*z,y-8*z,16*z,16*z),30,320,fill=c,width=round(1.9*z*S)); self.poly(P([(9,-7),(9,0),(2,-2)]),c)
        elif name=='health':
            self.circle(x,y,9*z,None,c,1.8*z);L([(-4,0),(-1,4),(5,-4)])
        elif name=='extension':
            L([(-8,-6),(-2,-6),(-2,-10),(3,-10),(3,-6),(8,-6),(8,-1),(12,-1),(12,4),(8,4),(8,9),(-8,9),(-8,3),(-3,3),(-3,-1),(-8,-1),(-8,-6)])
        elif name=='info':
            self.circle(x,y,9*z,None,c,1.8*z);self.circle(x,y-4*z,1.1*z,c);L([(0,-1),(0,5)])
        elif name=='star':
            pts=[((8 if i%2==0 else 3.5)*math.cos(math.radians(i*36-90)),(8 if i%2==0 else 3.5)*math.sin(math.radians(i*36-90))) for i in range(10)]
            pts.append(pts[0]);L(pts)
        elif name=='globe':
            self.circle(x,y,9*z,None,c,1.8*z); self.d.ellipse(self.box(x-4*z,y-9*z,8*z,18*z),outline=c,width=round(1.5*z*S));L([(-9,0),(9,0)])
        elif name=='migrate':
            L([(-8,-3),(8,-3),(3,-8)]);L([(8,3),(-8,3),(-3,8)])
        elif name=='sort':
            L([(-6,-8),(-6,8),(-10,4)]);L([(-6,8),(-2,4)]);L([(3,-8),(9,-8)]);L([(3,-3),(7,-3)]);L([(3,2),(5,2)])
    def status(self):
        self.txt(20,9,"9:41",12,bold=True)
        for i,h in enumerate([3,5,8,11]): self.rect(300+4*i,23-h,2.4,h,self.t['text'],r=1)
        self.d.arc(self.box(319,10,15,15),220,320,fill=self.t['text'],width=round(1.7*S));self.d.arc(self.box(322,15,9,9),220,320,fill=self.t['text'],width=round(1.7*S));self.circle(326,21,1.3,self.t['text'])
        self.rect(340,13,21,10,None,2,self.t['text']);self.rect(342,15,15,6,self.t['text'],1);self.rect(362,16,2,4,self.t['text'],1)
    def nav(self,active):
        self.rect(0,765,390,79,self.t['nav'])
        for cx,label,ic in [(65,'Library','library'),(195,'Activity','activity'),(325,'Browse','browse')]:
            on=label==active
            if on:self.rect(cx-28,774,56,31,self.t['container'],16)
            self.icon(cx,789,ic,self.t['oncontainer'] if on else self.t['muted'],22,fill=on)
            self.txt(cx,809,label,12,self.t['text'] if on else self.t['muted'],on,anchor='ma')
        self.rect(145,838,100,4,self.t['text'],2)
    def button(self,x,y,w,h,label,ic=None):
        self.rect(x,y,w,h,self.t['primary'],h/2)
        if ic:
            self.icon(x+25,y+h/2,ic,self.t['onprimary'],17);self.txt(x+w/2+8,y+h/2,label,14,self.t['onprimary'],True,'mm')
        else:self.txt(x+w/2,y+h/2,label,14,self.t['onprimary'],True,'mm')
    def progress(self,x,y,w,v,h=4):
        self.rect(x,y,w,h,self.t['line'],h/2);self.rect(x,y,w*v,h,self.t['primary'],h/2)
    def rule(self,y,x=16,w=358):self.line([(x,y),(x+w,y)],self.t['line'],.7)
    def cover(self,x,y,w,h,k):
        art=cover(k,round(w*S),round(h*S))
        mask=Image.new('L',art.size);ImageDraw.Draw(mask).rounded_rectangle((0,0,art.width-1,art.height-1),radius=round(min(10,w*.09)*S),fill=255)
        self.img.paste(art,self.p(x,y),mask)
    def top(self,title,sub=None,icons=('search','more')):
        self.txt(16,43,title,28,bold=True)
        if sub: self.txt(17,79,sub,13,self.t['muted'])
        for i,ic in enumerate(reversed(icons)): self.icon(352-48*i,61,ic)
    def tabrow(self,y,labels,active,gap=0):
        width=(358-gap*(len(labels)-1))/len(labels)
        for i,label in enumerate(labels):
            x=16+i*(width+gap)
            self.txt(x+width/2,y+20,label,14,self.t['primary'] if i==active else self.t['muted'],i==active,'mm')
            if i==active:self.rect(x+12,y+43,width-24,3,self.t['primary'],1.5)
        self.rule(y+47)
    def chip(self,x,y,label,active=False):
        w=max(68,self.measure(label,12,active)+26)
        self.rect(x,y,w,32,self.t['container'] if active else self.t['surface'],8,None if active else self.t['line'])
        self.txt(x+w/2,y+16,label,12,self.t['oncontainer'] if active else self.t['muted'],active,'mm')
        return w
TITLES=["The Blue Hour","Lantern District","A Quiet Orbit","Paper Moons","After the Rain","Northbound"]
def cover(k,w,h):
    # Original editorial cover art, hand-coded geometry; no external assets.
    rng=random.Random(508+k); palettes=[('#102B48','#94B8CE','#E2B46A','#091D32'),('#913B39','#F4C88B','#302C32','#4F2025'),('#132F35','#B8D7CF','#D6A86B','#243C42'),('#E3D7B7','#37414C','#B84C44','#F7EEDA'),('#436C72','#A9CED1','#EEDDD0','#294B58'),('#BCD2DA','#243A55','#F6E7C5','#5D7E8A')]
    bg,light,accent,deep=palettes[k%6]
    im=Image.new('RGB',(w,h),bg); d=ImageDraw.Draw(im)
    P=lambda p:(round(p[0]*w),round(p[1]*h)); poly=lambda pts,c:d.polygon([P(p) for p in pts],fill=c)
    ln=lambda pts,c,wd=.006:d.line([P(p) for p in pts],fill=c,width=max(1,round(w*wd)))
    ellipse=lambda x,y,rx,ry,c:d.ellipse([P((x-rx,y-ry)),P((x+rx,y+ry))],fill=c)
    if k==0:
        ellipse(.72,.28,.21,.15,accent)
        for i in range(8):
            x=i/8; height=rng.uniform(.18,.37)
            poly([(x,.82),(x,.82-height),(x+.1,.82-height),(x+.1,.82)],deep)
            for j in range(4):
                yy=.84-height+j*.055
                if yy<.78: d.rectangle([P((x+.025,yy)),P((x+.041,yy+.018))],fill=light)
        poly([(0,.9),(.35,.72),(.57,.76),(1,.62),(1,1),(0,1)],deep)
        for i in range(22):ln([(rng.random(),rng.uniform(.32,.72)),(rng.random(),rng.uniform(.75,.96))],bg,.003)
        # Two tiny silhouettes under the street lamp.
        ln([(.32,.76),(.32,.48),(.41,.48)],light,.012);ellipse(.41,.49,.04,.022,accent)
        for xx in [.43,.53]:
            ellipse(xx,.74,.031,.025,light);poly([(xx-.04,.78),(xx+.04,.78),(xx+.05,.9),(xx-.04,.9)],light)
    elif k==1:
        for i in range(7):
            xx=i*.16-.05
            poly([(xx,.83),(xx,.43),(xx+.08,.32),(xx+.16,.43),(xx+.16,.83)],deep)
            for j in range(2):
                ellipse(xx+.08,.48+j*.15,.035,.035,accent)
        poly([(0,.83),(.5,.59),(1,.83),(1,1),(0,1)],light)
        for yy in [.26,.39,.50]:ln([(0,yy),(1,yy+.03)],accent,.006)
        for i in range(6):ellipse(.08+i*.17,.28+((i%3)*.035),.03,.045,light)
    elif k==2:
        ellipse(.53,.43,.32,.23,light);ellipse(.58,.4,.26,.19,bg)
        for i in range(26):ellipse(rng.random(),rng.uniform(.2,.78),.005,.004,accent)
        poly([(.42,.8),(.45,.62),(.52,.55),(.59,.62),(.62,.8)],deep);ellipse(.52,.57,.09,.073,accent)
        ln([(.19,.64),(.52,.44),(.86,.37)],light,.008)
    elif k==3:
        for i in range(5):
            x=.16+i*.18;yy=.30+(i%2)*.08
            ellipse(x,yy,.085,.06,light if i%2 else accent)
        for i in range(4):
            x=i*.3-.1
            poly([(x,.8),(x+.25,.48),(x+.48,.76),(x+.3,1)],light)
        poly([(.36,.85),(.41,.65),(.59,.62),(.63,.83),(.54,.98),(.43,.98)],deep)
        ellipse(.5,.62,.072,.051,accent)
    elif k==4:
        for i in range(13):
            xx=rng.random(); poly([(xx-.02,.89),(xx-.02,.36),(xx+.08,.36),(xx+.08,.9)],deep)
        poly([(0,.86),(.32,.72),(.7,.7),(1,.88),(1,1),(0,1)],deep)
        for i in range(55):
            x=rng.random();y=rng.uniform(.2,.9);ln([(x,y),(x-.07,y+.12)],light,.003)
        poly([(.3,.67),(.5,.48),(.7,.67)],accent);ln([(.5,.67),(.5,.9)],accent,.012)
        ellipse(.51,.74,.04,.03,light);poly([(.47,.77),(.55,.77),(.58,.92),(.44,.92)],light)
    else:
        for p in [[(-.1,.7),(.23,.35),(.47,.75)],[(.27,.7),(.62,.25),(.91,.7)],[(.61,.7),(.95,.38),(1.2,.74)]]:poly(p,accent)
        poly([(0,.68),(.45,.59),(1,.73),(1,1),(0,1)],deep)
        poly([(.44,1),(.56,.65),(.8,.65),(.95,1)],light)
        for i in range(6):ln([(.48+i*.05,1),(.63+i*.03,.67)],bg,.007)
        ellipse(.32,.28,.11,.08,light)
    # Distinct typographic wordmark in a calm upper title band.
    d.rectangle([P((0,0)),P((1,.205))],fill=bg)
    lines=TITLES[k].upper().split(' ',1)
    f=ImageFont.truetype(str(font_root/'playfair-display'/'PlayfairDisplay_700Bold.ttf') if (font_root/'playfair-display'/'PlayfairDisplay_700Bold.ttf').is_file() else '/usr/share/fonts/truetype/dejavu/DejaVuSerif-Bold.ttf',max(8,int(w*.107)))
    ink='#F6EBDD' if k not in [3,5] else '#293D50'
    for i,l in enumerate(lines):
        d.text((int(w*.07),int(h*(.025+i*.075))),l,fill=ink,font=f)
    d.rectangle([P((0,.93)),P((1,1))],fill=deep)
    f2=ImageFont.truetype(str(font_root/'roboto'/'Roboto_700Bold.ttf') if (font_root/'roboto'/'Roboto_700Bold.ttf').is_file() else '/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf',max(7,int(w*.07)))
    d.text(P((.07,.945)),f"VOLUME 0{(k%4)+1}",font=f2,fill='#F6EBDD')
    return im
def phone(img,x,y,dark=False):
    c0=Canvas(img,(x-3,y-3));c0.rect(0,0,396,850,'#30343A',25)
    # draw screen within rounded clipping mask via separate canvas
    inner=Image.new('RGB',(390*S,844*S),DARK['surface'] if dark else LIGHT['surface'])
    return Canvas(inner,theme=DARK if dark else LIGHT),inner,(x,y)
def place(img,inner,xy):
    m=Image.new('L',inner.size,0);ImageDraw.Draw(m).rounded_rectangle((0,0,inner.width-1,inner.height-1),radius=22*S,fill=255)
    img.paste(inner,(round(xy[0]*S),round(xy[1]*S)),m)
def library(c,dark=False):
    t=c.t;c.status();c.top('Library','My shelves',('search','more'))
    c.tabrow(104,['All','Weekly','Favorites'],0)
    c.txt(16,164,'Continue reading',18,bold=True);c.icon(354,175,'more',t['muted'])
    # One editorial block, not a dashboard card.
    c.cover(16,199,74,104,0)
    c.txt(104,199,TITLES[0],17,bold=True)
    c.txt(104,223,'Chapter 12 · Page 8 of 20',13,t['muted'])
    c.progress(104,249,154,.4,3)
    c.txt(104,264,'40% read',12,t['muted'])
    c.button(270,251,104,48,'Resume','play')
    c.rule(321)
    c.txt(16,336,'Smart shelves',16,bold=True)
    x=16
    for lab in ['Reading','Unread','Downloaded','Completed']:
        x+=c.chip(x,368,lab,False)+7
    c.txt(16,418,'All manga',20,bold=True)
    c.txt(16,445,'6 titles',13,t['muted'])
    c.icon(304,437,'sort',t['muted']);c.icon(352,437,'grid',t['muted'])
    for i in range(6):
        row=i//3;col=i%3;x=16+122*col;y=476+198*row
        c.cover(x,y,114,152,i)
        c.fit(x,y+159,TITLES[i],13,113,bold=True)
        # Preserve art; expose unread metadata immediately beneath title.
        if i in (0,1,4):
            c.txt(x,y+177,{0:'3 unread',1:'New chapter',4:'2 unread'}[i],11,t['primary'],True)
    c.nav('Library')
def detail(c):
    t=c.t;c.status();c.icon(32,58,'back');c.txt(58,48,'Manga details',18,bold=True);c.icon(352,58,'more')
    c.cover(16,99,125,176,0)
    c.wrap(158,102,'The Blue Hour',27,210,bold=True,leading=31)
    c.txt(159,170,'Nara Ito',15,t['muted'])
    c.txt(159,197,'Ongoing',13,t['status'],True)
    c.txt(159,218,'Local collection',13,t['muted'])
    c.txt(159,243,'24 chapters',13,t['muted'])
    c.button(16,290,238,48,'Resume chapter 12','play')
    c.rect(266,290,50,48,None,14,t['line']);c.icon(291,314,'bookmark',t['primary'],22,True)
    c.rect(324,290,50,48,None,14,t['line']);c.icon(349,314,'down',t['primary'])
    c.txt(16,356,'Synopsis',18,bold=True)
    c.wrap(16,385,'A late-night train brings two strangers together as the city slips into the blue hour.',14,346,t['muted'],leading=19,max_lines=2)
    c.txt(16,431,'Read more',14,t['primary'],True)
    c.chip(16,461,'Slice of life');c.chip(113,461,'Mystery')
    c.rule(510);c.txt(16,528,'Chapters',20,bold=True);c.txt(16,558,'Newest first',13,t['muted']);c.icon(304,543,'filter',t['muted']);c.icon(352,543,'sort',t['muted'])
    for n,(title,meta,loaded) in enumerate([('Chapter 14','New · Dec 29',False),('Chapter 13','Unread · Dec 26',True),('Chapter 12 · The last train','Page 8 of 20 · Dec 21',True),('Chapter 11','Read · Dec 18',True)]):
        y=585+n*57
        if n==2: c.rect(8,y-4,374,55,t['container'],8)
        c.fit(16,y,title,15,278,bold=n<3)
        c.txt(16,y+23,meta,12,t['muted'])
        c.icon(351,y+18,'done' if loaded else 'down',t['primary'] if loaded else t['muted'])
        c.rule(y+52)
    c.rect(145,838,100,4,t['text'],2)
def manga_page(c,x,y,w,h):
    # Original black-and-white comic panel illustrations.
    c.rect(x,y,w,h,'#FCFCFB')
    # Panel 1: winter urban train facade.
    c.rect(x+12,y+12,w-24,179,'#E7E6E2',outline='#161616',width=1.6)
    c.rect(x+16,y+26,w-32,112,'#373F43')
    for i in range(11):
        xx=x+19+i*32;c.rect(xx,y+37,25,51,'#A5A8A5');c.rect(xx+3,y+40,20,45,'#DCDDD7')
    c.line([(x+16,y+113),(x+w-16,y+113)],'#161616',3)
    c.line([(x+16,y+140),(x+w-16,y+140)],'#686D6F',1)
    for i in range(14):c.line([(x+17+i*25,y+145),(x+15+i*25,y+187)],'#989C9C',.9)
    c.rect(x+25,y+21,121,27,'#FFFFFF',3,'#333333')
    c.txt(x+85,y+34,'LAST TRAIN · 00:18',10,'#202124',True,'mm')
    # Panel 2 & 3: character silhouette in doorway + window/night street.
    c.rect(x+12,y+201,178,183,'#D6D9D5',outline='#161616',width=1.6)
    c.rect(x+33,y+211,132,167,'#555A5C',outline='#1C2021',width=2)
    c.rect(x+41,y+218,116,153,'#858D8E')
    c.circle(x+94,y+253,22,'#24282A')
    c.poly([(x+63,y+278),(x+121,y+278),(x+138,y+371),(x+49,y+371)],'#2B3133')
    c.poly([(x+69,y+274),(x+92,y+281),(x+109,y+273),(x+98,y+313)],'#E8E7DF')
    c.rect(x+194,y+201,w-206,183,'#D7DAD9',outline='#161616',width=1.6)
    c.rect(x+202,y+208,w-222,170,'#41494B')
    for i in range(6):
        xx=x+203+i*27;hh=[70,96,80,126,61,82][i]
        c.rect(xx,y+377-hh,23,hh,'#111719')
        for j in range(3):c.rect(xx+5,y+381-hh+j*15,4,6,'#D6D9D5')
    c.circle(x+w-61,y+242,23,'#E9E9E2')
    for i in range(10):
        c.line([(x+206+i*17,y+208),(x+190+i*20,y+377)],'#A1ABAB',.65)
    c.rect(x+202,y+214,143,46,'#FFFFFF',14,'#242424')
    c.wrap(x+213,y+222,'It always gets quiet at this hour.',11,119,'#202124',leading=14)
    # Panel 4: platform perspective.
    c.rect(x+12,y+394,w-24,157,'#D7D7D5',outline='#161616',width=1.6)
    c.poly([(x+14,y+550),(x+99,y+413),(x+268,y+413),(x+w-14,y+550)],'#F3F2EB')
    for i in range(6):
        xx=x+14+i*(w-28)/5
        c.line([(x+183,y+411),(xx,y+549)],'#8A8B85',.8)
    for y0 in [435,463,503,548]:c.line([(x+14,y+y0),(x+w-14,y+y0)],'#898B87',.8)
    for xx in [x+90,x+260]:
        c.circle(xx,y+431,9,'#1B1E20');c.poly([(xx-9,y+443),(xx+9,y+443),(xx+15,y+488),(xx-14,y+488)],'#232729');c.line([(xx-6,y+488),(xx-9,y+518)],'#232729',5);c.line([(xx+6,y+488),(xx+9,y+518)],'#232729',5)
def reader(c):
    t=c.t;c.rect(0,0,390,844,'#14161A');c.status();c.icon(32,60,'back','#ECECF0');c.txt(58,42,'The Blue Hour',15,'#ECECF0',True);c.txt(58,64,'Chapter 12',12,'#B2B8C2');c.icon(304,56,'bookmark','#ECECF0');c.icon(352,56,'settings','#ECECF0')
    manga_page(c,0,92,390,563)
    c.rect(0,654,390,190,'#14161A')
    c.txt(16,671,'Page 8 of 20',14,'#ECECF0',True);c.txt(373,671,'40%',13,'#B2B8C2',False,'ra')
    c.rect(18,710,354,4,'#383D45',2);c.rect(18,710,142,4,'#9FC6F6',2);c.circle(160,712,7,'#9FC6F6')
    c.rect(16,746,48,48,None,14,'#555B64');c.icon(40,770,'prev','#ECECF0')
    c.rect(76,746,238,48,'#223D58',14);c.icon(104,770,'list','#D9E8FA');c.txt(195,770,'Chapter list',14,'#D9E8FA',True,'mm')
    c.rect(326,746,48,48,None,14,'#555B64');c.icon(350,770,'next','#ECECF0')
    c.rect(145,838,100,4,'#ECECF0',2)
def activity(c):
    t=c.t;c.status();c.top('Activity','Your reading and downloads',('more',))
    c.tabrow(104,['Updates','History','Downloads'],0)
    c.rect(16,165,358,89,t['raised'],12)
    c.icon(40,188,'down',t['primary']);c.txt(66,178,'1 downloading',15,bold=True);c.icon(350,188,'pause',t['primary'])
    c.txt(32,207,'Lantern District · Chapter 9',12,t['muted']);c.txt(352,207,'64%',12,t['text'],True,'ra');c.progress(32,232,326,.64,4)
    for di,(date,rows) in enumerate([('Today',[('The Blue Hour','Chapter 14',0,'New'),('Lantern District','Chapter 9',1,'Downloading')]),('Yesterday',[('Paper Moons','Chapter 16',3,'Downloaded'),('After the Rain','Chapter 5',4,'Unread')])]):
        y=272+di*233;c.txt(16,y,date,18,bold=True)
        for n,(title,chapter,k,state) in enumerate(rows):
            yy=y+34+n*89
            c.cover(16,yy,49,67,k);c.txt(81,yy+2,title,16,bold=True);c.txt(81,yy+25,chapter,13,t['muted'])
            c.txt(81,yy+46,state,12,t['primary'] if state!='Downloaded' else t['status'],True)
            c.icon(352,yy+30,'done' if state=='Downloaded' else 'pause' if state=='Downloading' else 'down',t['primary'])
            c.rule(yy+79)
    c.nav('Activity')
def browse(c):
    t=c.t;c.status();c.top('Browse','Find your next read',('more',))
    c.rect(16,104,358,48,t['raised'],24)
    c.icon(41,128,'search',t['muted']);c.txt(66,118,'Search manga across sources',14,t['muted'])
    c.txt(16,172,'Favorites',20,bold=True);c.txt(374,177,'Manage',13,t['primary'],True,'ra')
    rows=[('Local collection','On this device','Available','library'),('Sora Library','Language: English','Healthy','globe'),('Nusa Shelf','Bahasa Indonesia','Needs sign-in','globe')]
    for n,(title,meta,status,icon) in enumerate(rows):
        y=214+n*81
        c.rect(16,y+7,44,44,t['container'],10);c.icon(38,y+29,icon,t['oncontainer'])
        c.txt(74,y+5,title,16,bold=True);c.txt(74,y+28,meta,12,t['muted'])
        c.txt(74,y+46,status,11,t['primary'] if status=='Needs sign-in' else t['status'],True);c.icon(350,y+29,'chev',t['muted'])
        c.rule(y+73)
    c.txt(16,469,'Manage sources',20,bold=True)
    items=[('Extensions','Install, update or manage','extension'),('Source health','Check and resolve errors','health'),('Migration','Move manga between sources','migrate')]
    for i,(title,meta,icon) in enumerate(items):
        y=507+i*67;c.icon(35,y+20,icon,t['primary']);c.txt(63,y,title,15,bold=True);c.txt(63,y+23,meta,12,t['muted']);c.icon(351,y+20,'chev',t['muted']);c.rule(y+59)
    c.nav('Browse')
def sheet(filename,number,title,subtitle,frames,labels):
    W,H=1318,1040
    im=Image.new('RGB',(W*S,H*S),'#E9E5DD'); c=Canvas(im)
    c.txt(29,24,'TACHIYOMIDNP  /  2.0.0',12,'#315F91',True)
    c.txt(29,53,title,34,'#202124',True,serif=True)
    c.txt(29,99,subtitle,15,'#535962')
    c.txt(W-29,29,number,16,'#535962',True,'ra')
    for i,(fn,dark) in enumerate(frames):
        x=30+434*i;y=137
        phonec,inner,xy=phone(im,x,y,dark)
        fn(phonec)
        place(im,inner,xy)
        c.txt(x,994,labels[i],15,'#202124',True)
    c.txt(W-29,1018,'CONCEPT • fictional data, original art • 390 × 844 dp',11,'#535962',False,'ra')
    im.save(OUT/filename,optimize=True)
if __name__=="__main__":
    sheet('paper-ink-reading.png','01 / 02','Paper & Ink — the reading journey','Cover-first shelves. A clear next chapter. The comic owns the canvas.',[(library,False),(detail,False),(reader,True)],['01   Library & smart shelves','02   Manga details','03   Immersive reader'])
    sheet('paper-ink-activity.png','02 / 02','Paper & Ink — daily use','Useful status, familiar navigation and a dark theme that lets the covers lead.',[(activity,False),(browse,False),(library,True)],['04   Activity & downloads','05   Browse & source health','06   Library · Ink dark'])
