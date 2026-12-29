// node check-plugin.mjs dist/shader-background-phone.js : the header by Sunbird's own rules, then the script against a stand-in for Sunbird
import fs from 'fs'; const src=fs.readFileSync(process.argv[2],'utf8'); let bad=0; const fail=x=>{bad++;console.log('FAIL',x)};
const head={}; for(const line of src.split('\n')){if(!line.startsWith('//'))break;const m=line.match(/^\/\/ @(\S+)\s*(.*)$/);if(m)head[m[1]]=m[2].trim()}
// crates/runtime/src/permissions.rs: split on spaces, any unknown word refuses the plugin
const known='gateway rewrite gateway-send discord discord-read discord-write http database files file-picker messages global-shortcuts hooks native'.split(' ');
const perms=(head.permissions??'').split(/\s+/); for(const p of perms)if(!known.includes(p))fail('permission '+p); for(const p of['gateway','native'])if(!perms.includes(p))fail('missing '+p);
// crates/runtime/src/plugin_platform.rs: comma separated
if(!(head.platform??'').split(',').map(x=>x.trim()).some(x=>['android','android-arm64','mobile'].includes(x)))fail('platform '+head.platform); if(/__\w+__/.test(src))fail('unfilled template');
async function run(name,want,{native=true,link='',store={},error,status='240\n1\n\nscreen 9x9, 640x400, 6 ms a frame',active='sentinel.phone.theme.css',paste}={}){const t=[];let schema;const s=new Map(Object.entries(store));const ids=['sentinel.theme.css','sentinel.phone.theme.css'];
 const phoenix={ui:{toast:x=>t.push(x)},log:{error(){},info(){}},storage:{get:k=>s.get(k),set:(k,v)=>s.set(k,v),delete:k=>s.delete(k)},settings:{define:d=>{schema=d;return{link:link||d.link.default}}},onUnload(){},here:()=>({userId:'1'}),gateway:{ready:{},messageCreate:{}},on:(g,f)=>f({a:1}),sleep:async()=>{},themes:{list:()=>ids.map(id=>({id,name:id.includes('phone')?'Sentinel (phone)':'Sentinel',active:id===active}))},native:native?{load:async()=>{if(error)throw new Error(error);return 0},call:(i,n)=>n==='sunbird_shader_status'?status:undefined}:undefined};
 new Function('phoenix',src)(phoenix);await new Promise(r=>setTimeout(r,20));if(paste){schema.link.onChange(paste);await new Promise(r=>setTimeout(r,20))}
 const got=t.at(-1)??'(nothing)';if(!got.includes(want))fail(`${name}: ${got}`);else console.log('ok',name,'->',got);}
const link='https://x/y.so';
await run('not allowed','allow its native',{native:false});const baked=/const LINK = "https:/.test(src);
if(baked)await run('built-in link','drawing (640x400, 6 ms a frame)');else{await run('no link','paste the library');await run('pasted','drawing (640x400, 6 ms a frame)',{paste:link});}await run('saved link','drawing (640x400, 6 ms a frame)',{link});await run('after a crash','stays off this time',{link,status:'0\n0\nDiscord closed while the shader was on, so it stays off this time\n'});await run('wrong file','has SHA-256',{link,error:'has SHA-256'});await run('normal theme','pick "Sentinel (phone)"',{link,active:'sentinel.theme.css'});await run('no theme','no shader',{link,active:'',status:'0\n0\n\n'});await run('drawing failed','not drawing. no EGL (screen x)',{link,status:'0\n1\nno EGL\nscreen x'});
console.log(bad?bad+' FAILED':'ALL OK');process.exit(bad?1:0)
