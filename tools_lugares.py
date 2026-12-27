# Genera assets/lugares.txt: municipios, pedanías, estaciones y aeropuertos de España.
# Fuente: github.com/cristianemek/datos-referencia (CC BY 4.0) con datos del IGN/CNIG (CC BY 4.0), INE, Renfe y AESA.
import csv,sys,unicodedata,re
D=sys.argv[1]+'/'; rd=lambda f:csv.DictReader(open(D+f,encoding='utf-8'))
prov={r['province_code']:r['province'].split('/')[0] for r in rd('direcciones/provincias_es.csv')}
norm=lambda s:''.join(c for c in unicodedata.normalize('NFD',s.lower()) if unicodedata.category(c)!='Mn')
low={'de','del','la','las','los','el','y','en','a','o','i','les','els','da','do','das','dos','e','al','d','l'}
def title(s):
    m=re.match(r"^(.*?)\s*[\(,]\s*(LA|EL|LOS|LAS|L'|ELS|LES|A|O|AS|OS|SA|ES|LO)\)?$",s)
    if m: s=m[2]+('' if m[2].endswith("'") else ' ')+m[1]
    if s!=s.upper(): return s
    w=re.split(r"([ \-/'\(\)\.])",s.lower())
    return ''.join(x if (x in low and i>0) else x[:1].upper()+x[1:] for i,x in enumerate(w))
out=[];mun={};seen=set()
def add(n,d,la,lo,p):
    if not la: return
    k=(norm(n),d,round(float(la),2),round(float(lo),2))
    if k in seen: return
    seen.add(k); out.append((p,n,d,round(float(la)*1e4),round(float(lo)*1e4)))
for r in rd('direcciones/municipios_es.csv'):
    n=r['municipality'].split('/')[0]; mun[r['municipality_code']]=n; add(n,prov[r['province_code']],r['latitude'],r['longitude'],int(r['population'] or 0))
for r in rd('direcciones/entidades_poblacion_es.csv'):
    if r['type']!='nucleo' or int(r['population'] or 0)<15: continue
    n=title(r['name'].split('/')[0].strip()); m=mun.get(r['municipality_code'],'')
    if norm(n)==norm(m) or not m: continue
    add(n,m+' · '+prov[r['municipality_code'][:2]],r['latitude'],r['longitude'],int(r['population']))
for r in rd('lugares/estaciones_tren_es.csv'):
    if r['province_code'] in prov: add('Estación de tren de '+title(r['name']),mun.get(r['municipality_code'],'')+' · '+prov[r['province_code']],r['latitude'],r['longitude'],0)
for r in rd('lugares/aeropuertos_es.csv'):
    if r['iata'] and r['province_code'] in prov: add(title(r['name']),mun.get(r['municipality_code'],'')+' · '+prov[r['province_code']],r['latitude'],r['longitude'],5000)
out.sort(key=lambda x:-x[0])
with open('/home/claude/ralenti/assets/lugares.txt','w',encoding='utf-8') as f:
    for p,n,d,la,lo in out: f.write(f'{n}\t{d}\t{la}\t{lo}\t{p}\n')
print(len(out)); print(out[8500:8512])
