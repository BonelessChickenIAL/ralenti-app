# Genera Icons.java a partir de los SVG de Lucide (licencia ISC)
import re,sys,xml.etree.ElementTree as ET
from fontTools.svgLib.path import parse_path
from fontTools.pens.recordingPen import RecordingPen
from fontTools.pens.qu2cuPen import Qu2CuPen
D='/home/claude/npm/l/package/icons/'
want=dict(MAP='map',PHONE='smartphone',RADIO='radio',APPS='layout-grid',GEAR='settings',PLAY='play',PAUSE='pause',NEXT='skip-forward',PREV='skip-back',SEARCH='search',PLUS='plus',MINUS='minus',LOCATE='locate-fixed',X='x',BACK='arrow-left',CHEV='chevron-right',DOWN='chevron-down',STAR='star',HOME='house',WORK='briefcase',CLOCK='history',PIN='map-pin',BT='bluetooth',WIFI='wifi',CHECK='check',MIC='mic',BKSP='delete',OPEN='external-link',MUSIC='music',FOLDER='folder-heart',COMPASS='navigation',FUEL='fuel',VOL='volume-2',MUTE='volume-x',CAR='car',SHUFFLE='shuffle',INFO='info',REFRESH='refresh-cw',SUN='sun-moon',BOOT='power',BELL='bell-ring',FLAG='flag',
T_STRAIGHT='arrow-up',T_LEFT='corner-up-left',T_RIGHT='corner-up-right',T_SLEFT='arrow-up-left',T_SRIGHT='arrow-up-right',T_UTURN='undo-2',T_ROUND='rotate-ccw',T_FORK='split',T_MERGE='merge',SPLIT='columns-2',BAN='ban',WARN='triangle-alert',CONE='traffic-cone',WRENCH='wrench',SIREN='siren',SAVE='download')
def rec(d):
    p=RecordingPen(); parse_path(d,p); return p.value
def circ(cx,cy,rx,ry): return f'M{cx-rx} {cy}A{rx} {ry} 0 1 0 {cx+rx} {cy}A{rx} {ry} 0 1 0 {cx-rx} {cy}Z'
out=[]
for k,n in want.items():
    r=ET.parse(D+n+'.svg').getroot(); s=''
    for e in r:
        t=e.tag.split('}')[1]; g=lambda a,d=0: float(e.get(a,d))
        if t=='path': d=e.get('d')
        elif t=='circle': d=circ(g('cx'),g('cy'),g('r'),g('r'))
        elif t=='ellipse': d=circ(g('cx'),g('cy'),g('rx'),g('ry'))
        elif t=='line': d=f"M{g('x1')} {g('y1')}L{g('x2')} {g('y2')}"
        elif t in('polyline','polygon'): 
            a=re.split(r'[ ,]+',e.get('points').strip()); d='M'+'L'.join(f'{a[i]} {a[i+1]}' for i in range(0,len(a),2))+('Z' if t=='polygon' else '')
        elif t=='rect':
            x,y,w,h,q=g('x'),g('y'),g('width'),g('height'),g('rx',e.get('ry',0))
            d=f'M{x+q} {y}H{x+w-q}A{q} {q} 0 0 1 {x+w} {y+q}V{y+h-q}A{q} {q} 0 0 1 {x+w-q} {y+h}H{x+q}A{q} {q} 0 0 1 {x} {y+h-q}V{y+q}A{q} {q} 0 0 1 {x+q} {y}Z' if q else f'M{x} {y}H{x+w}V{y+h}H{x}Z'
        else: raise Exception(t)
        for op,a in rec(d):
            f=lambda pts:' '.join(f'{v:.2f}'.rstrip('0').rstrip('.') for p in pts for v in p)
            if op=='moveTo': s+='M '+f(a)+' '
            elif op=='lineTo': s+='L '+f(a)+' '
            elif op=='curveTo': s+='C '+f(a)+' '
            elif op=='qCurveTo': s+=('Q ' if len(a)==2 else 1/0)+f(a)+' '
            elif op=='closePath': s+='Z '
    out.append((k,s.strip()))
with open('/home/claude/ralenti/src/es/ralenti/ui/Icons.java','w') as f:
    f.write('''package es.ralenti.ui;

import android.graphics.Path;

/** Iconos de Lucide (licencia ISC), trazo de 2 sobre rejilla de 24. Generado por tools_icons.py. */
public final class Icons {
    private Icons() {}
''')
    for i,(k,s) in enumerate(out): f.write(f'    public static final int {k} = {i};\n')
    f.write('    private static final String[] D = {\n')
    for k,s in out: f.write(f'        "{s}",\n')
    f.write('''    };
    private static final Path[] CACHE = new Path[D.length];

    public static Path get(int i) {
        Path p = CACHE[i];
        if (p != null) return p;
        p = new Path();
        String[] t = D[i].split(" ");
        int k = 0;
        while (k < t.length) {
            char op = t[k++].charAt(0);
            if (op == 'M') { p.moveTo(f(t[k]), f(t[k + 1])); k += 2; }
            else if (op == 'L') { p.lineTo(f(t[k]), f(t[k + 1])); k += 2; }
            else if (op == 'Q') { p.quadTo(f(t[k]), f(t[k + 1]), f(t[k + 2]), f(t[k + 3])); k += 4; }
            else if (op == 'C') { p.cubicTo(f(t[k]), f(t[k + 1]), f(t[k + 2]), f(t[k + 3]), f(t[k + 4]), f(t[k + 5])); k += 6; }
            else p.close();
        }
        CACHE[i] = p;
        return p;
    }

    private static float f(String s) { return Float.parseFloat(s); }
}
''')
print(len(out),'iconos')
