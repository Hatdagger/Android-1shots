const codes=require(process.argv[2]+'/lib/codes.js').codes;
const G=0.3; const cells=new Map();
for(const k in codes){const z=codes[k]; if(!/^\d{5}$/.test(z.zip)) continue; const la=+z.latitude, lo=+z.longitude; if(!la||!lo||la<17||la>72||lo>-60) continue;
 const key=Math.floor(la/G)+','+Math.floor(lo/G); const cla=(Math.floor(la/G)+.5)*G, clo=(Math.floor(lo/G)+.5)*G; const d=(la-cla)**2+(lo-clo)**2;
 const c=cells.get(key); if(!c||d<c.d) cells.set(key,{zip:z.zip,la,lo,d});}
const arr=[...cells.values()].sort((a,b)=>a.zip.localeCompare(b.zip));
const s=arr.map(c=>c.zip+(Math.round(c.la*10)).toString(36)+'|'+(Math.round(-c.lo*10)).toString(36)).join(' ');
require('fs').writeFileSync('/home/claude/zipgrid.txt',s);
console.log(arr.length, s.length);
