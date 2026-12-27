import cairocffi as cr, math
def draw(s,note=False):
    sf=cr.ImageSurface(cr.FORMAT_ARGB32,s,s); c=cr.Context(sf); c.scale(s/96,s/96)
    if not note:
        r=20; c.new_sub_path()
        for a,b,k in((76,20,-90),(76,76,0),(20,76,90),(20,20,180)): c.arc(a,b,r-4,math.radians(k),math.radians(k+90))
        c.close_path(); g=cr.LinearGradient(0,4,0,92); g.add_color_stop_rgb(0,.13,.21,.25); g.add_color_stop_rgb(1,.05,.08,.10); c.set_source(g); c.fill()
    W=(1,1,1) if note else (.95,.94,.92)
    c.set_line_cap(cr.LINE_CAP_ROUND); cx,cy,R=48,56,30
    for i in range(9):
        a=math.radians(180+i*22.5); big=i%2==0
        c.set_source_rgba(*W,1 if i>1 or note else .45); c.set_line_width(5 if big else 3.4)
        q=R-(8 if big else 5); c.move_to(cx+q*math.cos(a),cy+q*math.sin(a)); c.line_to(cx+R*math.cos(a),cy+R*math.sin(a)); c.stroke()
    a=math.radians(180+33); c.set_source_rgb(*((1,1,1) if note else (1,.42,.29))); c.set_line_width(6.5)
    c.move_to(cx,cy); c.line_to(cx+23*math.cos(a),cy+23*math.sin(a)); c.stroke(); c.arc(cx,cy,6.5,0,7); c.fill()
    return sf
R='/home/claude/ralenti/res/'
for d,s in(('mdpi',48),('hdpi',72),('xhdpi',96),('xxhdpi',144)): draw(s).write_to_png(f'{R}mipmap-{d}/icon.png')
draw(48,True).write_to_png(R+'drawable-xhdpi/ic_note.png'); draw(384).write_to_png('/home/claude/test/out/icon.png')
