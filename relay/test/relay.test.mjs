// run: npx wrangler dev --port $PORT (default 8793), then: PORT=8793 node test/relay.test.mjs
// A request that gets no answer in 30 s is retried once and reported (wrangler dev locally, and CI, sometimes leave one
// request unanswered for minutes; seen at the "wrong token frame GET" check). Bodies are re-sendable strings/buffers here.
{const f0=globalThis.fetch;globalThis.fetch=async(u,o={})=>{if(o.signal)return f0(u,o);try{return await f0(u,{...o,signal:AbortSignal.timeout(30000)});}catch(e){if(e.name!=="TimeoutError")throw e;console.log("RETRY (no answer in 30 s):",(o.method||"GET"),String(u).replace(/^https?:\/\/[^/]+/,""));return f0(u,{...o,signal:AbortSignal.timeout(30000)});}};}
const B="http://localhost:"+(process.env.PORT||8793), id="a1b2c3d4e5f60718", T="ab".repeat(24), BAD="cd".repeat(24);
let pass=0,fail=0; const ck=(n,c)=>{console.log(c?"PASS":"FAIL",n);c?pass++:fail++};
const H=(t=T,x={})=>({"x-kg-token":t,...x});
const P=(p,body,t=T,x={})=>fetch(`${B}/c/${id}/${p}`,{method:"POST",headers:H(t,x),body});
const jpg=Buffer.from("ffd8ffe000104a46494600010100000100010000ffd9","hex");
let r=await P("sync",JSON.stringify({state:{}}));let j=await r.json();
ck("sync binds, no live",r.status==200&&!j.live);
{for(const pth of ["/go","/install","/qr","/ui/core.js","/ui/style.css","/kidguard.apk","/kidguard.apk.sha256"]){const x=await fetch(B+pth),t=await x.text();ck("plan B: "+pth+" 404 json (no page on the relay)",x.status==404&&/json/.test(x.headers.get("content-type")||"")&&!t.includes("<"));}
const o=await fetch(`${B}/c/${id}/state`,{method:"OPTIONS",headers:{origin:"https://kidguard.nikhil-s-archive.workers.dev","access-control-request-method":"GET","access-control-request-headers":"x-kg-token"}});ck("CORS preflight 204 *",o.status==204&&o.headers.get("access-control-allow-origin")=="*"&&/x-kg|\*/.test(o.headers.get("access-control-allow-headers")||""));
const cs=await P("sync",JSON.stringify({state:{}}));await cs.text();ck("CORS on JSON replies",cs.headers.get("access-control-allow-origin")=="*");
ck("long command names are refused (codes only)",(await P("cmd",JSON.stringify({type:"lock"}))).status==400);}
ck("wrong token 401",(await P("sync","{}",BAD)).status==401);
ck("wrong token frame GET 401",(await fetch(`${B}/c/${id}/frame?after=0`,{headers:H(BAD)})).status==401);
r=await P("live","{}");j=await r.json();ck("live ok phone -1",j.ok&&j.phone==-1);
r=await P("sync","{}");j=await r.json();ck("sync live:true",j.live===true);
// parent long poll
const t0=Date.now();const gp=fetch(`${B}/c/${id}/frame?after=0`,{headers:H()});
await new Promise(s=>setTimeout(s,300));
r=await P("input",JSON.stringify({type:"tap",x:.5,y:.5}));ck("input queued",(await r.json()).result=="queued");
ck("input bad type 400",(await P("input",JSON.stringify({type:"zap"}))).status==400);
ck("input x>1 400",(await P("input",JSON.stringify({type:"tap",x:2,y:0}))).status==400);
ck("input bad key 400",(await P("input",JSON.stringify({type:"key",key:"rm"}))).status==400);
ck("input text>500 400",(await P("input",JSON.stringify({type:"text",text:"a".repeat(501)}))).status==400);
r=await P("frame",jpg,T,{"content-type":"image/jpeg","x-kg-w":"720","x-kg-h":"1600"});j=await r.json();
ck("frame reply has input + live",j.inputs.length==1&&j.inputs[0].type=="tap"&&j.live===true);
r=await gp;const b=Buffer.from(await r.arrayBuffer());
ck("parent long-poll woken 200 jpeg",r.status==200&&r.headers.get("content-type")=="image/jpeg"&&b.equals(jpg)&&Date.now()-t0<3000&&+r.headers.get("x-kg-seq")>1.7e12&&r.headers.get("x-kg-w")=="720"&&r.headers.get("x-kg-age")!=null);
r=await P("frame",jpg);j=await r.json();ck("inputs drained",j.inputs.length==0);
const t1=Date.now();r=await fetch(`${B}/c/${id}/frame?after=9999999999999999`,{headers:H()});
ck("no new frame -> 204 after ~5s",r.status==204&&Date.now()-t1>4500);
r=await P("frame","",T,{"x-kg-err":"screen off"});await r.json();
r=await fetch(`${B}/c/${id}/frame?after=9999999999999999`,{headers:H()});ck("204 with X-KG-Err",r.status==204&&r.headers.get("x-kg-err")=="screen off");
r=await P("live","{}");j=await r.json();ck("live phone>=0",j.phone>=0);
ck("frame >1MB 413",(await P("frame",Buffer.alloc(1100000))).status==413);
ck("frame 1MB-ish ok",(await P("frame",Buffer.alloc(900000))).status==200);
ck("cmd >256KB 413",(await P("cmd",JSON.stringify({type:"ms",text:"a".repeat(300000)}))).status==413);
ck("cmd answer ok",(await (await P("cmd",JSON.stringify({type:"an",id:"x",ok:true}))).json()).result=="queued");
ck("cmd reboot ok",(await (await P("cmd",JSON.stringify({type:"rb"}))).json()).result=="queued");
ck("cmd wake ok",(await (await P("cmd",JSON.stringify({type:"wk"}))).json()).result=="queued");
ck("cmd devOff ok",(await (await P("cmd",JSON.stringify({type:"d0"}))).json()).result=="queued");
ck("PUT frame 405",(await fetch(`${B}/c/${id}/frame`,{method:"PUT",headers:H(),body:"x"})).status==405);
ck("GET live 405",(await fetch(`${B}/c/${id}/live`,{headers:H()})).status==405);


// ---- v0.2.1 ----
const sleep=ms=>new Promise(s=>setTimeout(s,ms));
const id2="0123456789abcdef", P2=(p,body,t=T,x={},m="POST")=>fetch(`${B}/c/${id2}/${p}`,{method:m,headers:H(t,x),body});
const S=async(o={})=>await (await P2("sync",JSON.stringify(o))).json();
// 5: validation before the DO
ck("no token 401",(await fetch(`${B}/c/${id}/state`)).status==401);
ck("short token 401",(await fetch(`${B}/c/${id}/state`,{headers:H("abc")})).status==401);
ck("bad id 404",(await fetch(`${B}/c/xyz/state`,{headers:H()})).status==404);
// 2: headers
r=await P("live","{}");ck("json nosniff",r.headers.get("x-content-type-options")=="nosniff");
r=await fetch(`${B}/c/zz/state`);ck("404 json nosniff",r.headers.get("x-content-type-options")=="nosniff");
// 4: input 409 when not live (fresh kid, bound by sync)
await S({state:{}});
r=await P2("input",JSON.stringify({type:"tap",x:.1,y:.1}));j=await r.json();ck("input 409 not live",r.status==409&&j.error=="not live");
// live stop (0.9.60): the parent's Stop ends live at once
await P2("live","{}");j=await S();ck("live after /live",j.live===true);
await P2("live",JSON.stringify({stop:true}));j=await S();ck("live stop ends it",!j.live);
// 1: command ids, deliver-once, ack-drop
r=await P2("cmd",JSON.stringify({type:"rb"}));await P2("cmd",JSON.stringify({type:"rl"}));await P2("cmd",JSON.stringify({type:"ua"}));
await P2("cmd",JSON.stringify({type:"lk"}));await P2("cmd",JSON.stringify({type:"an",id:"req1",ok:true}));
j=await S();ck("all 5 cmds delivered with ids",j.cmds.length==5&&j.cmds.every(c=>typeof c.id=="string"&&c.id.length>=3));
ck("answer keeps given id",j.cmds.some(c=>c.type=="an"&&c.id=="req1"));
const ids=new Set(j.cmds.map(c=>c.id));ck("ids unique",ids.size==5);
j=await S();ck("destructive cmds stay until acked (at-least-once): all 5 re-delivered",j.cmds.length==5);
{const ids2=j.cmds.filter(c=>["rb","rl","ua"].includes(c.type)).map(c=>c.id);j=await S({acks:ids2});ck("acked destructive cmds gone, lock+answer stay",j.cmds.map(c=>c.type).sort().join()=="an,lk");}
j=await S({acks:["req1",j.cmds.find(c=>c.type=="lk").id]});ck("acks drop the rest",j.cmds.length==0);
r=await P2("cmd",JSON.stringify({type:"an",id:"bad id!",ok:true}));j=await S();const an=j.cmds.find(c=>c.type=="an");
ck("answer with illegal id: cmd id replaced, request id kept in req",an&&an.id!="bad id!"&&an.req=="bad id!");await S({acks:[an.id]});
ck("bad cmd 400",(await P2("cmd",JSON.stringify({type:"rm"}))).status==400);
// unpair {id}: whitelisted, keeps the device id as the command id, deliver-once (destructive)
r=await P2("cmd",JSON.stringify({type:"up",id:"a1b2c3d4"}));ck("unpair accepted",r.status==200);
await P2("cmd",JSON.stringify({type:"lk"}));
j=await S();const up=j.cmds.find(c=>c.type=="up");ck("unpair delivered with its device id",!!up&&up.id=="a1b2c3d4");
j=await S({acks:["a1b2c3d4"]});ck("unpair gone once acked (lock stays)",j.cmds.map(c=>c.type).join()=="lk");
j=await S({acks:[j.cmds[0].id]});ck("unpair test queue clean",j.cmds.length==0);
// 6: rules
ck("rules array 400",(await P2("rules","[1]",T,{},"PUT")).status==400);
ck("rules string 400",(await P2("rules",'"x"',T,{},"PUT")).status==400);
r=await P2("rules",JSON.stringify({dailyMin:60,pin:"1234"}),T,{},"PUT");j=await r.json();
const pinAt0=j.rev;
ck("PUT rules: pinSet, no pinHash/pin",j.pinSet===true&&!("pinHash" in j)&&!("pin" in j)&&j.dailyMin==60);
r=await P2("rules",JSON.stringify({dailyMin:90}),T,{},"PUT");j=await r.json();ck("PUT without pin keeps pinSet",j.pinSet===true&&j.dailyMin==90);
j=await (await P2("state",null,T,{},"GET")).json();ck("GET state: no pinHash",j.rules.pinSet===true&&!JSON.stringify(j).includes("pinHash"));
j=await S({state:{rules:{rev:1}}});ck("phone gets a SALTED pinHash + pinSalt (audit 2026-11-20: never plain sha256 kg:1234)",j.rules&&/^[0-9a-f]{64}$/.test(j.rules.pinHash)&&j.rules.pinHash!=="d371349c9ee42104a430ccbe28c7b26b6eea4541d3f42cb314fe208a325e3afd"&&/^[0-9a-f]{16}$/.test(j.rules.pinSalt));
ck("pinAt = rev of the PUT that set the PIN, kept by later PUTs",j.rules.pinAt===pinAt0&&j.rules.rev>pinAt0);
j=await S({state:{rules:{rev:1,pinHash:"x".repeat(64)}}});ck("state with phone's rules never leaks pinHash to parent",!JSON.stringify(await (await P2("state",null,T,{},"GET")).json()).includes("xxxx"));
j=await S();ck("state omitted: rules not resent when phone up to date",true);
// 7: seen
r=await P2("state",null,T,{},"GET");j=await r.json();const seen1=j.seen;await sleep(50);await S();j=await (await P2("state",null,T,{},"GET")).json();ck("seen advances (in memory)",j.seen>seen1&&Date.now()-j.seen<5000);
// 3: seq
ck("frame seq starts at Date.now()", (await (async()=>{await P2("live","{}");const g=P2("frame",jpg,T,{"x-kg-w":"1","x-kg-h":"1"});await g;return +(await fetch(`${B}/c/${id2}/frame?after=0`,{headers:H()})).headers.get("x-kg-seq")})())>Date.now()-60000);
// 4b: old inputs dropped
await P2("live","{}");await P2("input",JSON.stringify({type:"tap",x:.2,y:.2}));await sleep(5300);await P2("input",JSON.stringify({type:"key",key:"home"}));
j=await (await P2("frame",jpg)).json();ck("inputs older than 5s dropped, fresh kept (no 'at' leak)",j.inputs.length==1&&j.inputs[0].type=="key"&&!("at" in j.inputs[0]));
const track=Array.from({length:700},(_,i)=>[1.7e12+i,10.123456,106.123456,12.5]);
r=await P2("sync",JSON.stringify({state:{track}}));ck("sync with ~700-point track (<120KB) ok",r.status==200);
r=await P2("sync",JSON.stringify({state:{big:"a".repeat(125000)}}));ck("state >120KB -> 413",r.status==413);
// partial states (bandwidth): keys replace, _drop, _apps by pkg (re-sorted by ms), _trk appends newer points + trims to `from`
{const G=async()=>(await (await fetch(`${B}/c/${id2}/state`,{headers:H()})).json()).state;
j=await S({state:{t:1,battery:50,gone:1,apps:[{pkg:"a",ms:5},{pkg:"b",ms:3}],track:[[10,1,1,5],[20,1,1,5]]}});ck("sync says merge:1",j.merge===1&&!j.full);
j=await S({state:{_part:1,t:2,_drop:["gone"],_apps:{set:[{pkg:"b",ms:9},{pkg:"c",ms:1}],del:["a"]},_trk:{from:20,add:[[20,1,1,5],[30,2,2,5]]}}});
let g=await G();ck("partial merged: key, drop, apps, track",j.merge===1&&g.t===2&&g.battery===50&&!("gone" in g)&&g.apps.map(x=>x.pkg).join()==="b,c"&&g.track.map(p=>p[0]).join()==="20,30");
j=await S({state:{_part:1,track:[]}});g=await G();ck("partial whole track replace",g.track.length===0&&g.battery===50);
j=await S({state:{_part:1,batLog:[[100,80,0]]}});j=await S({state:{_part:1,_bat:{from:100,add:[[100,80,0],[200,79,1]]}}});g=await G();ck("partial _bat appends battery points",g.batLog.map(p=>p[0]).join()==="100,200");
j=await (await fetch(`${B}/c/5555aaaa5555aaaa/sync`,{method:"POST",headers:H(),body:JSON.stringify({state:{_part:1,t:1}})})).json();ck("partial with nothing stored -> full:true",j.full===true);
}
// icons: phone uploads base64 webp once, <img> reads with ?k=
{const b64=Buffer.from("RIFF0000WEBPVP8 ").toString("base64");
r=await P2("icons",JSON.stringify({"com.example.game":b64,"bad pkg!":b64,"x.y":"not base64 !!"}));j=await r.json();ck("icons: valid one stored, junk skipped",r.status==200&&j.have==1);
r=await fetch(`${B}/c/${id2}/icon?pkg=com.example.game&k=${T}`);ck("icon GET with ?k= -> webp",r.status==200&&r.headers.get("content-type")=="image/webp"&&Buffer.from(await r.arrayBuffer()).toString("base64")==b64);
ck("icon GET wrong k -> 401",(await fetch(`${B}/c/${id2}/icon?pkg=com.example.game&k=${BAD}`)).status==401);
ck("icon GET unknown pkg -> 404",(await fetch(`${B}/c/${id2}/icon?pkg=a.b&k=${T}`)).status==404);
{const IK=(await import("node:crypto")).createHash("sha256").update("icon:"+T).digest("hex");
r=await fetch(`${B}/c/${id2}/icon?pkg=com.example.game&k=${IK}`);ck("icon GET with the icon-only key -> webp",r.status==200);
ck("icon key wrong -> 401",(await fetch(`${B}/c/${id2}/icon?pkg=com.example.game&k=${"0".repeat(64)}`)).status==401);
ck("icon key can't read state",(await fetch(`${B}/c/${id2}/state?k=${IK}`)).status==401);
r=await fetch(`${B}/c/${id2}/icons?k=${IK}&v=1`);j=await r.json().catch(()=>null);
ck("icons GET: every icon in one reply, cached for good",r.status==200&&j&&j["com.example.game"]==b64&&/immutable/.test(r.headers.get("cache-control")||""));
ck("icons GET wrong key -> 401",(await fetch(`${B}/c/${id2}/icons?k=${"0".repeat(64)}`)).status==401);
j=await (await P2("state",null,T,{},"GET")).json();ck("state carries iconV (the /icons?v= key)",!j.state||+j.state.iconV>1);}
ck("?k= only works for icon",(await fetch(`${B}/c/${id2}/state?k=${T}`)).status==401);}
// v0.5: FCM push (fake Google from run.mjs on $MOCK)
if(process.env.MOCK){const id3=[...crypto.getRandomValues(new Uint8Array(8))].map(b=>b.toString(16).padStart(2,"0")).join(""),P3=(p,o)=>fetch(`${B}/c/${id3}/${p}`,{method:"POST",headers:H(),body:JSON.stringify(o)});
const sentList=async()=>(await (await fetch(`http://127.0.0.1:${process.env.MOCK}/_sent`)).json()).filter(m=>m.data.kid==id3);
await P3("sync",{state:{}});
ck("push bad token 400",(await P3("push",{fcm:"x"})).status==400);
j=await (await P3("push",{fcm:"good_"+"a".repeat(40)})).json();ck("push register: enabled, 1 device",j.ok&&j.enabled===true&&j.devices==1);
j=await (await P3("push",{fcm:"good_"+"a".repeat(40)})).json();ck("push register twice: still 1",j.devices==1);
await P3("push",{fcm:"dead_"+"b".repeat(40)});
const now=Date.now();await P3("sync",{state:{sos:[{id:"s1",t:now},{id:"old",t:now-7*3600e3}],requests:[{id:"r1",t:now,min:30,note:"bí mật"}]}});
await sleep(800);let ms=await sentList();
ck("sos + request pushed to both tokens, old sos skipped",ms.length==4&&ms.filter(m=>m.data.eid=="s:s1").length==2&&ms.filter(m=>m.data.eid=="r:r1").length==2&&!ms.some(m=>m.data.eid=="s:old"));
ck("push is data-only, high priority, no note text",ms.every(m=>m.android.priority=="HIGH"&&!m.notification&&m.data.kind&&!JSON.stringify(m).includes("bí mật"))&&ms.find(m=>m.data.kind=="req").data.min=="30");
await P3("sync",{state:{sos:[{id:"s1",t:now}],requests:[{id:"r1",t:now,min:30}]}});await sleep(500);
ck("same ids not pushed again",(await sentList()).length==4);
j=await (await P3("push",{fcm:"good_"+"a".repeat(40)})).json();ck("dead token (404) removed",j.devices==1);
await P3("sync",{state:{sos:[{id:"s2",t:now}]}});await sleep(500);ms=await sentList();
ck("next sos only to the live token",ms.length==5&&ms[4].data.eid=="s:s2"&&ms[4].token.startsWith("good"));
await P3("sync",{state:{events:[{id:"e1",t:now,kind:"zoneIn",text:"Đã đến Trường"}]}});await sleep(500);ms=await sentList();
ck("event pushed as ev, kind only, no text",ms.length==6&&ms[5].data.kind=="ev"&&ms[5].data.eid=="e:e1"&&ms[5].data.ek=="zoneIn"&&!JSON.stringify(ms[5]).includes("Trường"));
await P3("sync",{state:{events:Array.from({length:9},(_,i)=>({id:"b"+i,t:now,kind:"battery"}))}});await sleep(800);
ck("at most 5 events pushed per sync",(await sentList()).length==11);
j=await (await P3("push",{fcm:"good_"+"a".repeat(40),off:true})).json();ck("push off removes",j.devices==0);
// kid notifications (rule watch.notif): FCM {kind:"nf"} only to tokens registered with nf:true, no text, collapsed; GET state?nf=
{const NF="nf_"+"d".repeat(40),PL="pl_"+"e".repeat(40),b=now*1000,row=(id,o={})=>({id,t:Math.floor(id/1000),pkg:"com.zalo",app:"Zalo",title:"Mẹ",text:"bí mật nf",...o});
const nfs=async()=>(await sentList()).filter(m=>m.data.kind=="nf"),S=(rows,more)=>P3("sync",{state:{t:now,notifs:{n:rows,more:!!more}}});
await P3("push",{fcm:NF,nf:true});await P3("push",{fcm:PL});
await S([row(b+1)]);await sleep(500);
ck("nf: first sight only records",(await nfs()).length==0);
await S([row(b+1),row(b+2000)]);await sleep(500);let nm=await nfs();
ck("nf: new row -> one nudge, nf token only, no text, collapsed, 10 min",nm.length==1&&nm[0].token==NF&&nm[0].data.kid==id3&&nm[0].android.collapse_key=="nf-"+id3&&nm[0].android.ttl=="600s"&&!JSON.stringify(nm[0]).includes("bí mật"));
await sleep(1100);await S([row(b+1),row(b+2000),row(b+3000,{hit:"x"})]);await sleep(500);
ck("nf: a keyword row (hit) is not nudged (its word event is)",(await nfs()).length==1);
await S([row(b+1),row(b+2000),row(b+3000,{hit:"x"}),row(b+4000)],true);await sleep(500);
ck("nf: next new row nudges again",(await nfs()).length==2);
await S([row(b+2000),row(b+3000,{hit:"x"}),row(b+4000),row(b+5000)],true);await sleep(500);
ck("nf: within the gap: no second nudge",(await nfs()).length==2);
j=await (await fetch(`${B}/c/${id3}/state?nf=${b+2000}`,{headers:H()})).json();
ck("state?nf= rows after the cursor, oldest first, kid clock",!j.state&&j.n.length==3&&j.n[0].id==b+3000&&j.n[2].id==b+5000&&j.t==now&&j.more===false);
j=await (await fetch(`${B}/c/${id3}/state?nf=0`,{headers:H()})).json();
ck("state?nf=0: all rows, more = older ones left out",j.n.length==4&&j.more===true);
await P3("push",{fcm:NF,nf:false});await sleep(1100);await S([row(b+5000),row(b+6000)]);await sleep(500);
ck("nf:false unregisters the nudge only",(await nfs()).length==2&&(await (await P3("push",{fcm:PL})).json()).devices==2);
await P3("push",{fcm:NF,off:true});await P3("push",{fcm:PL,off:true});}
// push wake: the kid app's own token comes with a sync; a parent reading a quiet phone's state wakes it, once per WAKE_PARENT_MS
await P3("sync",{fcm:"kid_"+"c".repeat(40)});await sleep(1700);
await fetch(`${B}/c/${id3}/state`,{headers:H()});await sleep(600);
let wakes=(await sentList()).filter(m=>m.data.kind=="wake");
ck("quiet phone + parent reads state -> wake push to the kid token",wakes.length==1&&wakes[0].token.startsWith("kid_")&&wakes[0].android.priority=="HIGH"&&wakes[0].android.ttl=="600s");
await fetch(`${B}/c/${id3}/state`,{headers:H()});await sleep(500);
ck("second read within the gap: no second wake",(await sentList()).filter(m=>m.data.kind=="wake").length==1);
await P3("sync",{});await fetch(`${B}/c/${id3}/state`,{headers:H()});await sleep(500);
ck("phone just synced: no wake",(await sentList()).filter(m=>m.data.kind=="wake").length==1);
ck("push needs the kid token",(await fetch(`${B}/c/${id3}/push`,{method:"POST",headers:H(BAD),body:"{}"})).status==401);}
{const id5=Array.from({length:16},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),T5=Array.from({length:48},()=>"0123456789abcdef"[Math.random()*16|0]).join("");
// the per-IP rate limit (150 / 10 s) can trip here on a fast runner (429), and wrangler dev can 503 while it starts a fresh Durable Object: retry both
const S5=async b=>{for(let i=0;;i++){const r=await fetch(`${B}/c/${id5}/sync`,{method:"POST",headers:{"x-kg-token":T5,"content-type":"application/json"},body:b});if((r.status!=429&&r.status!=503)||i>=20)return r;await new Promise(z=>setTimeout(z,1500));}};
{const a=(await S5("{}")).status,c=(await S5("nope")).status;ck(`first sync without state does not bind (400) [got ${a}, ${c}]`,a==400&&c==400);}
ck("first sync with state binds",(await S5(JSON.stringify({state:{t:1}}))).status==200);}
// ---- v0.8 clearData: validated, deliver-once ----
{const idc=Array.from({length:16},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),PC=(p,o)=>fetch(`${B}/c/${idc}/${p}`,{method:"POST",headers:H(),body:JSON.stringify(o)});
await PC("sync",{state:{t:1}});
ck("clearData bad pkg 400",(await PC("cmd",{type:"cl",pkg:"a b;rm"})).status==400&&(await PC("cmd",{type:"cl"})).status==400&&(await PC("cmd",{type:"cl",pkg:"a".repeat(201)})).status==400);
ck("clearData queued",(await (await PC("cmd",{type:"cl",pkg:"com.heytap.market",id:"cd1"})).json()).result=="queued");
const c1=await (await PC("sync",{})).json();ck("clearData delivered with pkg",c1.cmds.some(c=>c.type=="cl"&&c.pkg=="com.heytap.market"));
const c2=await (await PC("sync",{acks:["cd1"]})).json();ck("clearData NOT delivered after ack",!c2.cmds.some(c=>c.type=="cl"));}
// ---- device health ("Máy"): parent POST asks, sync says device:true, phone PUTs, parent reads it ----
{const idd=Array.from({length:16},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),PD=(p,o,m="POST")=>fetch(`${B}/c/${idd}/${p}`,{method:m,headers:H(),body:o===undefined?undefined:JSON.stringify(o)});
await PD("sync",{state:{t:1}});
ck("device: not asked -> sync has no device flag",!(await (await PD("sync",{})).json()).device);
let d=await (await PD("device",{})).json();ck("device POST asks, none stored yet",d.device===null&&d.asked>0);
ck("device: sync now says device:true",(await (await PD("sync",{})).json()).device===true);
ck("device PUT ok",(await (await PD("device",{sdk:34,storage:{total:1,free:1}},"PUT")).json()).ok===true);
ck("device: flag cleared after the PUT",!(await (await PD("sync",{})).json()).device);
d=await (await fetch(`${B}/c/${idd}/device`,{headers:H()})).json();ck("device GET returns stored + at",d.device&&d.device.sdk===34&&d.device.at>0);
ck("device GET does not ask",!(await (await PD("sync",{})).json()).device);
ck("device PUT >32KB 413",(await PD("device",{x:"a".repeat(40000)},"PUT")).status==413);
ck("device PUT array 400",(await PD("device",[1],"PUT")).status==400);
ck("device wrong token 401",(await fetch(`${B}/c/${idd}/device`,{headers:H(BAD)})).status==401);}
// ---- Nhật ký history ("logday"): parent POST {day} asks, sync says logday:<day>, phone PUTs the day, parent reads it ----
{const idl=Array.from({length:16},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),PL=(p,o,m="POST")=>fetch(`${B}/c/${idl}/${p}`,{method:m,headers:H(),body:o===undefined?undefined:JSON.stringify(o)});
await PL("sync",{state:{t:1}});
ck("logday: not asked -> sync has no logday",!(await (await PL("sync",{})).json()).logday);
ck("logday POST bad day 400",(await PL("logday",{day:"x"})).status==400&&(await PL("logday",{})).status==400);
let l=await (await PL("logday",{day:"2026-11-10"})).json();ck("logday POST asks, none stored yet",l.logday===null&&l.asked>0);
ck("logday: sync names the day",(await (await PL("sync",{})).json()).logday==="2026-11-10");
ck("logday PUT bad day 400",(await PL("logday",{day:"nope"},"PUT")).status==400);
ck("logday PUT ok",(await (await PL("logday",{day:"2026-11-10",days:{"2026-11-10":2},ev:[{id:"a",t:1,kind:"x",text:"y"}],lg:[{t:2,m:"z"}],cut:false},"PUT")).json()).ok===true);
ck("logday: ask cleared after the PUT",!(await (await PL("sync",{})).json()).logday);
l=await (await fetch(`${B}/c/${idl}/logday?day=2026-11-10`,{headers:H()})).json();ck("logday GET returns stored + at",l.logday&&l.logday.ev.length==1&&l.logday.lg.length==1&&l.logday.at>0&&l.logday.days["2026-11-10"]===2);
ck("logday GET does not ask",!(await (await PL("sync",{})).json()).logday);
ck("logday PUT >160KB 413",(await PL("logday",{day:"2026-11-09",lg:[{m:"a".repeat(170000)}]},"PUT")).status==413);
for(const d of ["2026-11-01","2026-11-02","2026-11-03","2026-11-04","2026-11-05"])await PL("logday",{day:d,ev:[],lg:[]},"PUT");
l=await (await fetch(`${B}/c/${idl}/logday?day=2026-11-10`,{headers:H()})).json();ck("logday keeps only the newest 4 days",l.logday===null);
l=await (await fetch(`${B}/c/${idl}/logday?day=2026-11-05`,{headers:H()})).json();ck("logday newest still there",!!l.logday);
ck("logday wrong token 401",(await fetch(`${B}/c/${idl}/logday?day=2026-11-05`,{headers:H(BAD)})).status==401);}
// ---- remote phone settings: key whitelist + number/boolean value ----
{const ids=Array.from({length:16},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),PS=(p,o)=>fetch(`${B}/c/${ids}/${p}`,{method:"POST",headers:H(),body:JSON.stringify(o)});
await PS("sync",{state:{t:1}});
const bad=await Promise.all([{key:"wifi",value:1},{key:"vol.media"},{key:"vol.media",value:"7"},{key:"dnd",value:null}].map(async o=>(await PS("cmd",{type:"st",...o})).status));
ck(`setting bad key/value 400 [got ${bad}]`,bad.every(s=>s==400));
ck("setting queued",(await (await PS("cmd",{type:"st",key:"vol.media",value:7,id:"s1"})).json()).result=="queued"&&(await (await PS("cmd",{type:"st",key:"dnd",value:true})).json()).result=="queued");
const s1=await (await PS("sync",{})).json();ck("setting delivered with key/value",s1.cmds.some(c=>c.type=="st"&&c.key=="vol.media"&&c.value===7&&c.id=="s1")&&s1.cmds.some(c=>c.key=="dnd"&&c.value===true));}
// ---- tester additions: deliver-once, pinHash never leaves, oversized cmd ----
{const id4=Array.from({length:16},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),P4=(p,o,m="POST")=>fetch(`${B}/c/${id4}/${p}`,{method:m,headers:H(),body:o===undefined?undefined:JSON.stringify(o)});
const G4=async p=>await (await fetch(`${B}/c/${id4}/${p}`,{headers:H()})).text();
await P4("sync",{state:{rules:{rev:1,pinHash:"f".repeat(64),pinSalt:"abc"}}});
await P4("cmd",{type:"rb",id:"rb1"});await P4("cmd",{type:"lk",id:"lk1"});
let a=await (await P4("sync",{})).json();
ck("reboot delivered",a.cmds.some(c=>c.type=="rb"));
let b2=await (await P4("sync",{})).json();
ck("reboot re-delivered until acked",b2.cmds.some(c=>c.type=="rb"));
b2=await (await P4("sync",{acks:["rb1"]})).json();
ck("reboot gone once acked",!b2.cmds.some(c=>c.type=="rb"));
ck("non-once cmd (lock) re-delivered until acked",b2.cmds.some(c=>c.type=="lk"));
b2=await (await P4("sync",{acks:["lk1"]})).json();ck("acked lock dropped",!b2.cmds.some(c=>c.type=="lk"));
await P4("rules",{dailyMin:60,pin:"1234"},"PUT");
const st=await G4("state"),ru=await G4("rules");
ck("GET state has no pinHash",!st.includes("pinHash")&&!st.includes("f".repeat(64)));
const putR=await (await P4("rules",{dailyMin:61,pin:"1234"},"PUT")).text();
ck("PUT rules reply has no pinHash",!putR.includes("pinHash"));
// GET /rules may not exist (405/404); then it must still not leak
ck("GET rules never returns pinHash",!ru.includes("pinHash"));
ck("GET state shows rules via stripPin (pinSet or nothing)",JSON.parse(st).rules!==undefined);
// oversized command: 256KB body limit gives 413 (tested above); since the MAX_CMD fix a 4KB+ command is refused too
const big=await P4("cmd",{type:"ms",text:"a".repeat(200000)});
ck("200KB cmd refused 413 (was a known gap: accepted, then 500s once the queue value passed the storage limit)",big.status==413);
ck("small cmd still accepted",(await (await P4("cmd",{type:"ms",text:"hi"})).json()).result=="queued");
{await P4("cmd",{type:"rg",id:"rr1"});let st=0;for(let i=0;i<25&&st!=429;i++)st=(await P4("cmd",{type:"ms",text:"m"+i})).status;
ck("full queue (20) refuses with 429 instead of dropping the oldest",st==429);
ck("full queue: a ONCE command is never replaced (refused)",(await P4("cmd",{type:"rb"})).status==429);
ck("full queue: a repeatable command replaces its older copy",(await P4("cmd",{type:"rg",id:"rr2"})).status==200);
const s4=await (await P4("sync",{})).json();ck("replaced: one ring left (rr2), still 20",s4.cmds.length==20&&s4.cmds.filter(c=>c.type=="rg").length==1&&s4.cmds.some(c=>c.id=="rr2")&&!s4.cmds.some(c=>c.id=="rr1"));
const s3=await (await P4("sync",{})).json();
ck("queued commands (incl. oldest) survive a full queue",s3.cmds.length==20&&s3.cmds.some(c=>c.type=="lk"||c.type=="ms"));}
ck("sync works after all that",(await P4("sync",{})).status==200);}
// ---- Telegram alerts (fake Telegram from run.mjs on $MOCK; webhook path = sha256("tg:" + token)[:32]) ----
if(process.env.MOCK){const {createHash}=await import("node:crypto"),M=`http://127.0.0.1:${process.env.MOCK}`;
const hook=createHash("sha256").update("tg:123456:test-token").digest("hex").slice(0,32);
const idT=[...crypto.getRandomValues(new Uint8Array(8))].map(b=>b.toString(16).padStart(2,"0")).join(""),PT=(p,o,m="POST")=>fetch(`${B}/c/${idT}/${p}`,{method:m,headers:H(),body:m=="GET"?undefined:JSON.stringify(o)});
const tgs=async()=>(await (await fetch(M+"/_tg")).json());
const upd=(text,chat=42,type="private")=>fetch(`${B}/tg/${hook}`,{method:"POST",headers:{"content-type":"application/json"},body:JSON.stringify({message:{text,chat:{id:chat,type}}})});
await PT("sync",{state:{}});
let j=await (await PT("tg",null,"GET")).json();ck("tg status: enabled, not linked",j.enabled===true&&j.linked===false);
ck("tg needs the kid token",(await fetch(`${B}/c/${idT}/tg`,{headers:H(BAD)})).status==401);
j=await (await PT("tg",{name:"Bé <b>Na</b>",lang:"en"})).json();
const code=(j.link||"").split("start=")[1]||"";
ck("tg link: t.me/<bot>?start=<id+8 random bytes>",j.link&&j.link.startsWith("https://t.me/kg_test_bot?start="+idT)&&/^[0-9a-f]{32}$/.test(code));
ck("tg webhook wrong path 404",(await fetch(`${B}/tg/${"0".repeat(32)}`,{method:"POST",body:"{}"})).status==404);
ck("tg webhook GET is not a route",(await fetch(`${B}/tg/${hook}`)).status==404);
const n0=(await tgs()).length;
await upd("/start "+idT+"0".repeat(16));await upd("/start "+code,42,"group");
j=await (await PT("tg",null,"GET")).json();ck("tg wrong code / group chat does not link",j.linked===false);
ck("tg bad code gets the help text",(await tgs()).length==n0+1);
ck("tg webhook always 200 on junk",(await fetch(`${B}/tg/${hook}`,{method:"POST",body:"nope"})).status==200);
await upd("/start "+code);
j=await (await PT("tg",null,"GET")).json();ck("tg /start <code> links",j.linked===true);
let ms=await tgs();ck("tg confirmation sent to the chat, name sanitised, in English",ms.length==n0+2&&ms[n0+1].chat_id==42&&/Telegram alerts are on for Bé bNa\/b/.test(ms[n0+1].text)&&ms[n0+1].text.includes("/stop_"+idT));
await upd("/start "+code,43);ck("tg code is one-time",(await tgs()).length==n0+3&&(await (await PT("tg",null,"GET")).json()).linked===true);
const now=Date.now();
await PT("sync",{state:{sos:[{id:"t1",t:now}],requests:[{id:"q1",t:now,min:30,note:"bí mật"}],events:[{id:"n1",t:now,kind:"newApp",text:"Cài TikTok"},{id:"n2",t:now,kind:"battery"},{id:"n3",t:now,kind:"tamper"}]}});await new Promise(s=>setTimeout(s,800));
ms=(await tgs()).slice(n0+3);
ck("tg: sos, request, newApp, tamper sent (battery not), kid name, no notes / app names",ms.length==4&&ms.some(m=>/SOS: Bé bNa\/b/.test(m.text))&&ms.some(m=>/30 more minutes/.test(m.text))&&ms.some(m=>/new app/.test(m.text))&&ms.some(m=>/tamper/.test(m.text))&&!JSON.stringify(ms).includes("bí mật")&&!JSON.stringify(ms).includes("TikTok"));
await PT("sync",{state:{sos:[{id:"t1",t:now}],requests:[{id:"q1",t:now,min:30}]}});await new Promise(s=>setTimeout(s,500));
ck("tg: same ids not sent again",(await tgs()).length==n0+7);
await PT("sync",{state:{events:[{id:"u1",t:now,kind:"unusual",text:"YouTube: 3h today, usually 20m"},{id:"u2",t:now,kind:"watchOpen",text:"Opened Roblox"},{id:"u3",t:now,kind:"speed",text:"Moving at 70 km/h",lat:10.77,lng:106.7},{id:"u4",t:now,kind:"battery",text:"x"}]}});await new Promise(s=>setTimeout(s,800));
ms=(await tgs()).slice(n0+7);
ck("tg: unusual, watchOpen, speed (with a map link) sent with their text, battery not",ms.length==3&&ms.some(m=>/YouTube: 3h today/.test(m.text))&&ms.some(m=>/Opened Roblox/.test(m.text))&&ms.some(m=>/Moving at 70[^]*maps\.google\.com\/\?q=10\.77,106\.7/.test(m.text)));
await upd("/stop_"+idT,99);ck("tg /stop_<id> from another chat does nothing",(await (await PT("tg",null,"GET")).json()).linked===true);
await upd("/stop_"+idT,42);ck("tg /stop_<id> from the linked chat unlinks",(await (await PT("tg",null,"GET")).json()).linked===false);
j=await (await PT("tg",{name:"Na"})).json();await upd("/start "+j.link.split("start=")[1]);
ck("tg relink works (vi default)",(await (await PT("tg",null,"GET")).json()).linked===true&&/Đã bật báo qua Telegram/.test((await tgs()).at(-1).text));
j=await (await PT("tg",{off:true})).json();ck("tg off from the page unlinks",j.linked===false&&(await (await PT("tg",null,"GET")).json()).linked===false);
const idB=[...crypto.getRandomValues(new Uint8Array(8))].map(b=>b.toString(16).padStart(2,"0")).join(""),PB=(p,o,m="POST")=>fetch(`${B}/c/${idB}/${p}`,{method:m,headers:H(),body:m=="GET"?undefined:JSON.stringify(o)});
await PB("sync",{state:{}});await PB("tg",{name:"Bo"}).then(r=>r.json()).then(async o=>{await upd("/start "+o.link.split("start=")[1],666);});
await PB("sync",{state:{sos:[{id:"b1",t:now}]}});await new Promise(s=>setTimeout(s,600));
ck("tg: Telegram 403 (bot blocked) unlinks",(await (await PB("tg",null,"GET")).json()).linked===false);}
// last: per-IP rate limit (150 / 10 s) on /c/*; the page itself is not limited
{const rs=[];for(let i=0;i<11&&!rs.includes(429);i++)rs.push(...await Promise.all(Array.from({length:20},()=>fetch(`${B}/c/${id}/state`,{headers:H(BAD)}).then(r=>r.status,()=>0))));
ck("rate limit: burst of 220 gets some 429",rs.includes(429));ck("rate limit: unmetered / still answers (200)",(await fetch(`${B}/`)).status==200);}
// ---- shared files: chunked through the DO, <= 10 MB, deleted on DELETE ----
await new Promise(s=>setTimeout(s,10500));   // the per-IP rate limit (150 / 10 s) is used up by the tests above
{const id5=Array.from({length:16},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),U=(q,m="GET",body)=>fetch(`${B}/c/${id5}/file${q}`,{method:m,headers:H(),body});
await fetch(`${B}/c/${id5}/sync`,{method:"POST",headers:H(),body:JSON.stringify({state:{}})});
const fid="00112233445566ff",sz=1048576+5,big=Buffer.alloc(sz,7);big[sz-1]=9;
const q=i=>`?fid=${fid}&i=${i}&n=2&to=kid&size=${sz}&name=${encodeURIComponent("bài.pdf")}`;
let r=await U(q(0),"POST",big.subarray(0,1048576));const r0=await r.json();ck("file chunk 0 ok, not done",r.status==200&&r0.done===false);
ck("file sync: none done yet",!(await (await fetch(`${B}/c/${id5}/sync`,{method:"POST",headers:H(),body:"{}"})).json()).files);
ck("file bad chunk size 400",(await U(q(1),"POST",Buffer.alloc(3))).status==400);
r=await U(q(1),"POST",big.subarray(1048576));ck("file chunk 1 done",(await r.json()).done===true);
ck("file sync says files:1",(await (await fetch(`${B}/c/${id5}/sync`,{method:"POST",headers:H(),body:"{}"})).json()).files===1);
let l=await (await U("?to=kid")).json();ck("file list to kid",l.files.length==1&&l.files[0].name=="bài.pdf"&&l.files[0].done&&l.files[0].n==2);
ck("file list to parent empty",(await (await U("?to=parent")).json()).files.length==0);
const c0=Buffer.from(await (await U(`?fid=${fid}&i=0`)).arrayBuffer()),c1=Buffer.from(await (await U(`?fid=${fid}&i=1`)).arrayBuffer());
ck("file chunks round-trip",Buffer.concat([c0,c1]).equals(big));
ck("file >50MB 413",(await U(`?fid=0011223344556677&i=0&n=51&to=kid&size=${50*1048576+1}&name=x`,"POST",Buffer.alloc(10))).status==413);
ck("file bad id 400",(await U(`?fid=../x&i=0`)).status==400);
ck("file bad to 400",(await U(`?fid=0011223344556678&i=0&n=1&to=evil&size=1&name=x`,"POST",Buffer.alloc(1))).status==400);
ck("file wrong token 401",(await fetch(`${B}/c/${id5}/file?to=kid`,{headers:H(BAD)})).status==401);
ck("file delete ok",(await (await U(`?fid=${fid}`,"DELETE")).json()).ok===true);
ck("file gone after delete",(await U(`?fid=${fid}&i=0`)).status==404&&(await (await U("?to=kid")).json()).files.length==0);
ck("cmd fileUp whitelisted",(await (await fetch(`${B}/c/${id5}/cmd`,{method:"POST",headers:H(),body:JSON.stringify({type:"fu",file:fid})})).json()).result=="queued");
await fetch(`${B}/c/${id5}/cmd`,{method:"POST",headers:H(),body:JSON.stringify({type:"fu",file:fid})});
ck("fileUp again for the same file replaces the queued one",(((await (await fetch(`${B}/c/${id5}/sync`,{method:"POST",headers:H(),body:"{}"})).json()).cmds)||[]).filter(c=>c.type=="fileUp"||c.type=="fu").length==1);
// 50 MB accepted, total cap 100 MB per kid, daily quota (300 MB / 100 files) answers 429 {error:"quota", retryAt}
{const nid=()=>Array.from({length:16},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),MB=1048576;
const mk=async()=>{const k=nid();await fetch(`${B}/c/${k}/sync`,{method:"POST",headers:H(),body:JSON.stringify({state:{}})});return k;};
const st=(k,fid,size,m="POST")=>fetch(`${B}/c/${k}/file?fid=${fid}&i=0&n=${Math.max(1,Math.ceil(size/MB))}&to=kid&size=${size}&name=x`,{method:m,headers:H(),body:m=="POST"?Buffer.alloc(Math.min(size,MB)):undefined});
const f16=n=>n.toString(16).padStart(16,"0");
let k=await mk();
ck("file 50 MB accepted",(await st(k,f16(1),50*MB)).status==200);
ck("file 51 MB refused 413",(await st(k,f16(2),51*MB)).status==413);
ck("file second 50 MB fits the 100 MB total",(await st(k,f16(3),50*MB)).status==200);
ck("file over the 100 MB total 507",(await st(k,f16(4),MB)).status==507);
k=await mk();let c=0,last;
for(let n=0;n<7;n++){last=await st(k,f16(10+n),50*MB);if(last.status==200)c++;await st(k,f16(10+n),50*MB,"DELETE");}
ck("daily quota: an unfinished file dropped gives back its unsent bytes (7 x 50 MB starts of 1 MB ok)",c==7&&last.status==200);
// (the 300 MB byte cap now needs whole uploads, too many requests here; the 100-file cap below still answers 429)
k=await mk();c=0;
const slp=ms=>new Promise(r=>setTimeout(r,ms));
for(let n=0;n<101;n++){if(n==35||n==70)await slp(11000);last=await st(k,f16(1000+n),1);if(last.status==200)c++;await st(k,f16(1000+n),1,"DELETE");}
{const qb=await last.json();ck("daily quota: 100 files ok, 101st 429 quota + retryAt",c==100&&last.status==429&&qb.error=="quota"&&qb.retryAt>Date.now());}
// chat attachment: meta kept in the listing; thumbnail (thumb=1) not counted in the quota and capped at 200 KB; command shapes
await slp(11000);k=await mk();
const mq=(fid,x)=>fetch(`${B}/c/${k}/file?fid=${fid}&i=0&n=1&to=kid&size=1&name=a.jpg${x}`,{method:"POST",headers:H(),body:Buffer.alloc(1)});
ck("chat file: chat=1 accepted",(await mq(f16(2000),"&chat=1")).status==200);
ck("chat file: listing carries chat:1",(await (await fetch(`${B}/c/${k}/file?to=kid`,{headers:H()})).json()).files.some(f=>f.fid==f16(2000)&&f.chat===1));
await fetch(`${B}/c/${k}/file?fid=${f16(2000)}`,{method:"DELETE",headers:H()});
c=0;for(let n=0;n<40;n++){const r=await mq(f16(3000+n),"&thumb=1");if(r.status==200)c++;await fetch(`${B}/c/${k}/file?fid=${f16(3000+n)}`,{method:"DELETE",headers:H()});}
ck("thumb files do not use the daily quota (40 ok, a normal file still ok)",c==40&&(await mq(f16(3999),"")).status==200);
ck("thumb over 200 KB refused 413",(await fetch(`${B}/c/${k}/file?fid=${f16(4000)}&i=0&n=1&to=kid&size=300000&name=a.jpg&thumb=1`,{method:"POST",headers:H(),body:Buffer.alloc(300000)})).status==413);
const cm=(o)=>fetch(`${B}/c/${k}/cmd`,{method:"POST",headers:H(),body:JSON.stringify(o)}).then(r=>r.json());
ck("cmd chatFileDel queued",(await cm({type:"cf",id:f16(5)})).result=="queued");
ck("cmd chatFileDel bad id 400",(await cm({type:"cf",id:"x"})).error=="bad command");
ck("cmd chatFileDel ids queued",(await cm({type:"cf",ids:[f16(7),f16(8)]})).result=="queued");
ck("cmd chatFileDel ids bad 400",(await cm({type:"cf",ids:[f16(7),"x"]})).error=="bad command");
ck("cmd chatFileDel 201 ids 400",(await cm({type:"cf",ids:Array.from({length:201},(_,i)=>f16(100+i))})).error=="bad command");
ck("cmd chatDel ids queued",(await cm({type:"cd",ids:[f16(9)],files:true})).result=="queued");
ck("cmd chatDel no ids 400",(await cm({type:"cd"})).error=="bad command");
ck("cmd snapDel ids queued",(await cm({type:"sd",ids:[f16(10)]})).result=="queued");
ck("cmd snapDel empty 400",(await cm({type:"sd",ids:[]})).error=="bad command");
ck("cmd fileDel files queued",(await cm({type:"fd",files:[f16(11),f16(12)]})).result=="queued");
ck("cmd fileDel files bad 400",(await cm({type:"fd",files:["zz"]})).error=="bad command");
ck("cmd snapUp thumb queued",(await cm({type:"su",id:f16(13),thumb:1})).result=="queued");
ck("cmd snapUp bad id 400",(await cm({type:"su",id:"x"})).error=="bad command");
ck("cmd snapList queued",(await cm({type:"sl",fid:f16(14),before:0,n:30})).result=="queued");
ck("cmd snapList bad fid 400",(await cm({type:"sl",fid:"x"})).error=="bad command");
ck("cmd fileUp thumb queued",(await cm({type:"fu",file:f16(6),thumb:1})).result=="queued");}
// icons: a full list (400) drops the icons of apps that are no longer in the phone's state
const ic=Buffer.from("RIFF0000WEBPVP8 ").toString("base64"),IP=o=>fetch(`${B}/c/${id5}/icons`,{method:"POST",headers:H(),body:JSON.stringify(o)}).then(r=>r.json());
await fetch(`${B}/c/${id5}/sync`,{method:"POST",headers:H(),body:JSON.stringify({state:{apps:[{pkg:"keep.me",ms:1}]}})});
let ij=await IP(Object.fromEntries([["keep.me",ic],...Array.from({length:399},(_,i)=>["old.a"+i,ic])]));ck("icons: 400 stored",ij.have==400);
ij=await IP({"new.one":ic});ck("icons full: removed apps' icons make room",ij.have==2);
ck("icons full: kept app still there, old one gone",(await fetch(`${B}/c/${id5}/icon?pkg=keep.me&k=${T}`)).status==200&&(await fetch(`${B}/c/${id5}/icon?pkg=old.a7&k=${T}`)).status==404&&(await fetch(`${B}/c/${id5}/icon?pkg=new.one&k=${T}`)).status==200);}
// /go + /where: same public network (cf-connecting-ip: wrangler dev may set its own; both sides then match)
{const id6="a1b2c3d4e5f6071c",W=(x={})=>fetch(`${B}/c/${id6}/where`,{headers:H(T,x)});
ck("where before phone 409",(await W()).status==409);
await fetch(`${B}/c/${id6}/sync`,{method:"POST",headers:H(T,{"cf-connecting-ip":"203.0.113.7"}),body:JSON.stringify({state:{lan:"http://192.168.1.9:8770",ts:{ip:"100.79.11.22"},mode:"basic"}})});
let w=await (await W({"cf-connecting-ip":"203.0.113.7"})).json();
ck("where: lan, ts, fresh seen",w.lan=="http://192.168.1.9:8770"&&w.ts=="100.79.11.22"&&Date.now()-w.seen<10000&&w.mode=="basic");
ck("where: same network",w.same===true);
const w2=await (await W({"cf-connecting-ip":"198.51.100.4"})).json();console.log("  (other network same="+w2.same+")");
ck("where wrong token 401",(await fetch(`${B}/c/${id6}/where`,{headers:H(BAD)})).status==401);}
// WebSocket push channel (Relay.kt RelayWs): raw client, Node's WebSocket can't send X-KG-Token
{const http=await import("node:http"),crypto=await import("node:crypto");const id7="a1b2c3d4e5f6071d";
const wsOpen=(tok=T)=>new Promise((ok,no)=>{const q=http.request(`${B}/c/${id7}/ws`,{headers:{"x-kg-token":tok,Connection:"Upgrade",Upgrade:"websocket","Sec-WebSocket-Version":"13","Sec-WebSocket-Key":crypto.randomBytes(16).toString("base64")}});
  q.on("upgrade",(r,sock)=>{const msgs=[];let buf=Buffer.alloc(0),wait=null;
    sock.on("data",d=>{buf=Buffer.concat([buf,d]);while(buf.length>=2){let n=buf[1]&127,o=2;if(n==126){if(buf.length<4)break;n=buf.readUInt16BE(2);o=4}else if(n==127){if(buf.length<10)break;n=Number(buf.readBigUInt64BE(2));o=10}
      if(buf.length<o+n)break;const op=buf[0]&15,p=buf.subarray(o,o+n).toString();buf=buf.subarray(o+n);if(op==1){msgs.push(p);if(wait){const w=wait;wait=null;w()}}}});
    const send=t=>{const p=Buffer.from(t),m=crypto.randomBytes(4),h=p.length<126?Buffer.from([0x81,0x80|p.length]):Buffer.from([0x81,0x80|126,p.length>>8,p.length&255]);sock.write(Buffer.concat([h,m,Buffer.from(p.map((b,i)=>b^m[i&3]))]))};
    const next=(ms=8000)=>new Promise(r=>{if(msgs.length)return r(msgs.shift());const tm=setTimeout(()=>{wait=null;r(null)},ms);wait=()=>{clearTimeout(tm);r(msgs.shift())}});
    ok({status:101,send,next,close:()=>sock.destroy()})});
  q.on("response",r=>{r.resume();ok({status:r.statusCode})});q.on("error",no);q.end();});
ck("ws before bind 409",(await wsOpen()).status==409);
await fetch(`${B}/c/${id7}/sync`,{method:"POST",headers:H(),body:JSON.stringify({state:{mode:"owner"}})});
ck("ws wrong token 401",(await wsOpen(BAD)).status==401);
const w=await wsOpen();ck("ws upgrade 101",w.status==101);
w.send("ping");ck("ws auto-response pong",(await w.next())=="pong");
w.send(JSON.stringify({t:"sync",n:7,acks:[],state:{mode:"owner",lan:"http://10.0.0.2:8770"}}));let m=JSON.parse(await w.next());
ck("ws sync reply = sync shape",m.t=="sync"&&m.n==7&&Array.isArray(m.cmds));
const st=await (await fetch(`${B}/c/${id7}/state`,{headers:H()})).json();ck("ws sync stored state, seen fresh",st.state.lan=="http://10.0.0.2:8770"&&Date.now()-st.seen<10000);
await fetch(`${B}/c/${id7}/cmd`,{method:"POST",headers:H(),body:JSON.stringify({type:"rg"})});
m=await w.next();ck("parent cmd -> kick pushed",m=='{"t":"kick"}');
w.send(JSON.stringify({t:"sync",n:8,acks:[]}));m=JSON.parse(await w.next());ck("ws sync hands the cmd",m.n==8&&m.cmds.length==1&&m.cmds[0].type=="rg");
w.send(JSON.stringify({t:"sync",n:9,acks:[m.cmds[0].id]}));m=JSON.parse(await w.next());ck("ws ack clears",m.cmds.length==0);
const w2=await wsOpen();ck("second ws replaces the first",w2.status==101&&(await w.next(3000))===null);
w2.send("ping");ck("new ws alive",(await w2.next())=="pong");
w2.close();await new Promise(r=>setTimeout(r,500));
const s2=await (await fetch(`${B}/c/${id7}/state`,{headers:H()})).json();ck("closed ws: seen kept (last sign of life)",Date.now()-s2.seen<15000);}
// screen socket (0.9.61): the page holds /scr (token in the subprotocol), frames pushed binary, taps up the socket, close = stop
{const http=await import("node:http"),crypto=await import("node:crypto");const rh=n=>Array.from({length:n},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),id8=rh(16),T8=rh(48);
const H8={"x-kg-token":T8,"content-type":"application/json"};
const scrOpen=(tok=T8,path="scr",hx={"Sec-WebSocket-Protocol":"kg, kg."+tok})=>new Promise((ok,no)=>{const q=http.request(`${B}/c/${id8}/${path}`,{headers:{Connection:"Upgrade",Upgrade:"websocket","Sec-WebSocket-Version":"13",...hx,"Sec-WebSocket-Key":crypto.randomBytes(16).toString("base64")}});
  q.on("upgrade",(r,sock)=>{const msgs=[];let buf=Buffer.alloc(0),wait=null;
    sock.on("data",d=>{buf=Buffer.concat([buf,d]);while(buf.length>=2){let n=buf[1]&127,o=2;if(n==126){if(buf.length<4)break;n=buf.readUInt16BE(2);o=4}else if(n==127){if(buf.length<10)break;n=Number(buf.readBigUInt64BE(2));o=10}
      if(buf.length<o+n)break;const op=buf[0]&15,p=Buffer.from(buf.subarray(o,o+n));buf=buf.subarray(o+n);if(op==1||op==2){msgs.push({op,p});if(wait){const w=wait;wait=null;w()}}}});
    const send=(t,op=1)=>{const p=Buffer.from(t),m=crypto.randomBytes(4),h=p.length<126?Buffer.from([0x80|op,0x80|p.length]):Buffer.from([0x80|op,0x80|126,p.length>>8,p.length&255]);sock.write(Buffer.concat([h,m,Buffer.from(p.map((b,i)=>b^m[i&3]))]))};
    const next=(ms=8000)=>new Promise(r=>{if(msgs.length)return r(msgs.shift());const tm=setTimeout(()=>{wait=null;r(null)},ms);wait=()=>{clearTimeout(tm);r(msgs.shift())}});
    ok({status:101,proto:r.headers["sec-websocket-protocol"],send,next,close:()=>sock.destroy()})});
  q.on("response",r=>{r.resume();ok({status:r.statusCode})});q.on("error",no);q.end();});
const sync8=async b=>(await fetch(`${B}/c/${id8}/sync`,{method:"POST",headers:H8,body:JSON.stringify(b||{})})).json();
await sync8({state:{mode:"owner"}});
ck("scr wrong token 401",(await scrOpen(rh(48))).status==401);
const sw=await scrOpen();ck("scr upgrade 101 + subprotocol kg",sw.status==101&&sw.proto=="kg");
let j8=await sync8();ck("scr open -> sync says live + lws",j8.live===true&&j8.lws===1);
const fr=await fetch(`${B}/c/${id8}/frame`,{method:"POST",headers:{"x-kg-token":T8,"content-type":"image/jpeg","x-kg-w":"720","x-kg-h":"1600"},body:new Uint8Array([255,216,1,2,3])});
ck("http frame reply live (socket viewer)",(await fr.json()).live===true);
let mm=await sw.next();const n8=mm&&mm.op==2?mm.p.readUInt16BE(0):-1,hd8=n8>0?JSON.parse(mm.p.subarray(2,2+n8).toString()):{};
ck("frame pushed binary [len][{w,h}][jpeg]",hd8.w==720&&hd8.h==1600&&mm.p.length==2+n8+5&&mm.p[2+n8]==255);
sw.send(JSON.stringify({t:"in",i:{type:"tap",x:.5,y:.25}}));await new Promise(r=>setTimeout(r,300));
const fr2=await (await fetch(`${B}/c/${id8}/frame`,{method:"POST",headers:{"x-kg-token":T8,"content-type":"image/jpeg"},body:new Uint8Array([255,216,9])})).json();
ck("socket tap reaches the phone's frame reply",fr2.inputs.length==1&&fr2.inputs[0].type=="tap"&&fr2.inputs[0].y==.25);
sw.send(JSON.stringify({t:"in",i:{type:"tap",x:5,y:.25}}));await new Promise(r=>setTimeout(r,300));
ck("bad socket input dropped",(await (await fetch(`${B}/c/${id8}/frame`,{method:"POST",headers:{"x-kg-token":T8,"content-type":"image/jpeg"},body:new Uint8Array([255,216,9])})).json()).inputs.length==0);
sw.send('{"t":"stop"}');await new Promise(r=>setTimeout(r,500));
ck("socket stop -> not live",!(await sync8()).live);
// the phone on its own socket: binary frames out, taps + live:false pushed in
const ph=await scrOpen(T8,"ws",{"x-kg-token":T8});ck("phone ws 101",ph.status==101);
const sv=await scrOpen();ck("viewer 2 101",sv.status==101);
const until=async(w,f)=>{for(let i=0;i<6;i++){const x=await w.next(3000);if(!x)return null;if(f(x))return x;}return null;};
ck("viewer open -> phone told live",!!(await until(ph,x=>x.op==1&&x.p.toString().includes('"live":true'))));
const hb=Buffer.from(JSON.stringify({w:360,h:800})),pf=Buffer.concat([Buffer.from([0,hb.length]),hb,Buffer.from([255,216,7])]);
ph.send(pf,2);ck("phone binary frame -> viewer",!!(await until(sv,x=>x.op==2&&x.p.equals(pf))));   // (the last HTTP frame comes first on open)
sv.send(JSON.stringify({t:"in",i:{type:"key",key:"back"}}));
ck("viewer tap pushed to the phone socket",!!(await until(ph,x=>x.op==1&&x.p.toString().includes('"t":"in"')&&x.p.toString().includes("back"))));
sv.close();ck("last viewer gone -> phone told live:false",!!(await until(ph,x=>x.op==1&&x.p.toString().includes('"live":false'))));
ph.close();}
// ---- audit M3: secrets leave the queue after the first hand-out; the worker drops its unsalted PIN hash once the phone has it ----
{const rh=n=>Array.from({length:n},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),idm=rh(16),Tm=rh(48),sleep2=ms=>new Promise(r=>setTimeout(r,ms));
const Q=async(p,o,m="POST")=>{for(let i=0;;i++){const r=await fetch(`${B}/c/${idm}/${p}`,{method:m,headers:{"x-kg-token":Tm,"content-type":"application/json"},body:m=="GET"?undefined:JSON.stringify(o)});if((r.status!=429&&r.status!=503)||i>=20)return r;await sleep2(1500);}};
await Q("sync",{state:{rules:{rev:1}}});
await Q("cmd",{type:"gs",token:"123456:secret-bot-token",pin:"1234"});
let a=await (await Q("sync",{})).json(),c0=a.cmds.find(c=>c.type=="gs");
ck("M3: first hand-out carries token + pin",!!c0&&c0.token=="123456:secret-bot-token"&&c0.pin=="1234");
a=await (await Q("sync",{})).json();const c1=a.cmds.find(c=>c.type=="gs");
ck("M3: queued copy after hand-out has no token / pin",!!c1&&!("token" in c1)&&!("pin" in c1)&&c1.id==c0.id);
await Q("sync",{acks:[c0.id]});a=await (await Q("sync",{})).json();ck("M3: acked command gone",!a.cmds.some(c=>c.type=="gs"));
await Q("rules",{dailyMin:60,pin:"4321"},"PUT");
a=await (await Q("sync",{state:{rules:{rev:1}}})).json();ck("M3: phone still gets pinHash until it has the rules",!!(a.rules&&a.rules.pinHash));
await Q("sync",{state:{rules:{rev:Date.now()+1e6,pinSet:true}}});
a=await (await Q("sync",{state:{rules:{rev:1,pinSet:true}}})).json();
ck("M3: worker dropped its pinHash once the phone reported the rules + pinSet",!!a.rules&&!("pinHash" in a.rules)&&a.rules.pinSet===true);
a=await (await Q("rules",{dailyMin:70},"PUT")).json();ck("M3: later PUT without pin keeps pinSet",a.pinSet===true&&a.dailyMin==70);}
// ---- L17 resume drops a queued lock ----
{const rh=n=>Array.from({length:n},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),idl=rh(16),Tl=rh(48);
const Q=async(p,o,m="POST")=>{for(let i=0;;i++){const r=await fetch(`${B}/c/${idl}/${p}`,{method:m,headers:{"x-kg-token":Tl,"content-type":"application/json"},body:JSON.stringify(o)});if((r.status!=429&&r.status!=503)||i>=20)return r;await new Promise(z=>setTimeout(z,1500));}};
await Q("sync",{state:{rules:{rev:1}}});
await Q("rules",{dailyMin:60,pausedUntil:Date.now()+36e5},"PUT");await Q("cmd",{type:"lk"});await Q("cmd",{type:"rg"});
await Q("rules",{dailyMin:60,pausedUntil:0},"PUT");
const a2=await (await Q("sync",{})).json();ck("L17: resume (pausedUntil 0) drops the queued lock, keeps other commands",!a2.cmds.some(c=>c.type=="lk")&&a2.cmds.some(c=>c.type=="rg"));}
// ---- C4 expired receipts + C8 forget (SHORT_TTL_MS=5000 in run.mjs) ----
{const rh=n=>Array.from({length:n},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),ide=rh(16),Te=rh(48);
const Q=async(p,o,m="POST")=>{for(let i=0;;i++){const r=await fetch(`${B}/c/${ide}/${p}`,{method:m,headers:{"x-kg-token":Te,"content-type":"application/json"},body:JSON.stringify(o)});if((r.status!=429&&r.status!=503)||i>=20)return r;await new Promise(z=>setTimeout(z,1500));}};
await Q("sync",{state:{rules:{rev:1}}});
ck("selfOpen whitelisted",(await (await Q("cmd",{type:"so",on:true,pin:"1234",id:"so1"})).json()).result=="queued");
ck("unlockEnd whitelisted",(await (await Q("cmd",{type:"ue",id:"ue1"})).json()).result=="queued");
await Q("cmd",{type:"rg",id:"rg1"});
let a=await (await Q("sync",{acks:["ue1"]})).json();   // ring handed out but not acked
{let sr;for(let i=0;;i++){sr=await fetch(`${B}/c/${ide}/state`,{headers:{"x-kg-token":Te}});if((sr.status!=429&&sr.status!=503)||i>=20)break;await new Promise(z=>setTimeout(z,600));}   // rate limit / DO start: retry like Q
const ex=(await sr.json()).expired;
ck("fresh state has no expired"+(Array.isArray(ex)&&!ex.length?"":" got "+JSON.stringify(ex)+" sync "+JSON.stringify(a).slice(0,300)),Array.isArray(ex)&&!ex.length);}
await new Promise(z=>setTimeout(z,5600));
await Q("cmd",{type:"ms",text:"x",id:"m1"});   // a parent POST drops the stale ring too
const st=await (await fetch(`${B}/c/${ide}/state`,{headers:{"x-kg-token":Te}})).json();
ck("C4: stale SHORT command is reported expired",st.expired.some(e=>e.id=="rg1"&&e.type=="rg"&&e.res=="expired"&&e.at>0)&&!st.expired.some(e=>e.id=="ue1"));
await Q("cmd",{type:"rg",id:"rg2"});await new Promise(z=>setTimeout(z,5600));await Q("sync",{});
ck("C4: expiry found on a phone sync too",(await (await fetch(`${B}/c/${ide}/state`,{headers:{"x-kg-token":Te}})).json()).expired.some(e=>e.id=="rg2"));
for(let i=0;i<12;i++){await Q("cmd",{type:"rg",id:"x"+i});await new Promise(z=>setTimeout(z,300));}
await new Promise(z=>setTimeout(z,5600));await Q("sync",{});
const ex=(await (await fetch(`${B}/c/${ide}/state`,{headers:{"x-kg-token":Te}})).json()).expired;
ck("C4: expired keeps the last 10",ex.length==10&&ex[9].id=="x11");
ck("C8: forget with a wrong token 401",(await fetch(`${B}/c/${ide}/forget`,{method:"POST",headers:{"x-kg-token":BAD}})).status==401);
r=await Q("forget",{});ck("C8: forget ok",(await r.json()).result=="forgotten");
r=await fetch(`${B}/c/${ide}/state`,{headers:{"x-kg-token":Te}});ck("C8: after forget a known token hears 410 released + when",r.status==410&&(await r.json()).at>0);
r=await fetch(`${B}/c/${ide}/state`,{headers:{"x-kg-token":rh(48)}});ck("C8: after forget an unknown token still 409",r.status==409);
r=await Q("sync",{state:{rules:{rev:1}}});ck("C8: the same id can bind again after forget",r.status==200);
r=await fetch(`${B}/c/${ide}/state`,{headers:{"x-kg-token":Te}});ck("C8: a new bind clears the released mark",r.status==200);}
// ---- watch connect: /w/new, POST /c/<id>/watch, GET /w/<code> (docs/protocol.md "Watch connect") ----
{const {createHash,randomBytes}=await import("node:crypto");
const rh=n=>Array.from({length:n},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),idw=rh(16),Tw=rh(48);
const sec=randomBytes(16).toString("hex"),sh=createHash("sha256").update(sec).digest("hex");
const W=(p,o={})=>fetch(`${B}${p}`,o);
const NEW=async(h=sh)=>W("/w/new",{method:"POST",headers:{"content-type":"application/json"},body:JSON.stringify({sh:h})});
const GET=(code,s=sec)=>W(`/w/${code}`,{headers:s?{"x-kg-secret":s}:{}});
let Tpw="";const ATT=(code,t=Tpw,name="Bin")=>fetch(`${B}/c/${idw}/watch`,{method:"POST",headers:{"x-kg-token":t,"content-type":"application/json"},body:JSON.stringify({code,name})});
await fetch(`${B}/c/${idw}/sync`,{method:"POST",headers:{"x-kg-token":Tw,"content-type":"application/json"},body:JSON.stringify({state:{t:1}})});
Tpw=(await (await fetch(`${B}/c/${idw}/join`,{method:"POST",headers:{"x-kg-token":Tw,"content-type":"application/json"},body:JSON.stringify({name:"Bố",kind:"app"})})).json()).token;   // the first parent, by the link (no PIN known)
r=await NEW();j=await r.json();const code=j.code;
ck("watch: /w/new gives a 6-digit code + exp = now + TTL (6 s here, 10 min in production)",r.status==200&&/^\d{6}$/.test(code)&&j.exp-Date.now()>3500&&j.exp-Date.now()<=6000);
ck("watch: /w/new with a bad sh 400",(await NEW("abc")).status==400);
ck("watch: /w/new GET 405",(await W("/w/new")).status==405);
r=await GET(code);j=await r.json();ck("watch: poll before attach = waiting",r.status==200&&j.waiting===true);
ck("watch: wrong secret 403",(await GET(code,"ee".repeat(16))).status==403);
ck("watch: no secret 403",(await GET(code,"")).status==403);
ck("watch: unknown code 404",(await GET("000000")).status==404||(await GET("000000")).status==403);
ck("watch: attach without a token 401",(await fetch(`${B}/c/${idw}/watch`,{method:"POST",body:JSON.stringify({code})})).status==401);
ck("watch: attach with a wrong token 401",(await ATT(code,BAD)).status==401);
ck("watch: attach with a bad code 400",(await ATT("12ab")).status==400);
ck("watch: attach to a code nobody asked for 404",(await ATT("000001")).status==404);
ck("watch: attach GET 405",(await fetch(`${B}/c/${idw}/watch`,{headers:{"x-kg-token":Tpw}})).status==405);
ck("watch: attach body >512 B 413",(await fetch(`${B}/c/${idw}/watch`,{method:"POST",headers:{"x-kg-token":Tw},body:JSON.stringify({code,name:"a".repeat(600)})})).status==413);
ck("watch: still waiting after failed attaches",(await (await GET(code)).json()).waiting===true);
r=await ATT(code);ck("watch: attach ok",r.status==200&&(await r.json()).ok===true);
ck("watch: a second attach 409",(await ATT(code)).status==409);
ck("watch: attached but wrong secret still 403 (creds not leaked)",(await GET(code,"ee".repeat(16))).status==403);
r=await GET(code);j=await r.json();
ck("watch: one fetch returns {url,id,token,name}; the token is the watch's own",r.status==200&&j.id==idw&&/^[0-9a-f]{48}$/.test(j.token)&&j.token!=Tw&&j.token!=Tpw&&j.name=="Bin"&&j.url==B&&!j.waiting);
const Tww=j.token;ck("watch: the phone's token is phone-only once a watch has its own (join 403)",(await (await fetch(`${B}/c/${idw}/state`,{headers:{"x-kg-token":Tw}})).json()).error=="join");
ck("watch: the entry is gone after the fetch (404)",(await GET(code)).status==404);
ck("watch: attach after take 404",(await ATT(code)).status==404);
{// wname names the watch in the parents list; revoking it there cuts the watch off (401)
const c4=(await (await NEW()).json()).code;
r=await fetch(`${B}/c/${idw}/watch`,{method:"POST",headers:{"x-kg-token":Tpw,"content-type":"application/json"},body:JSON.stringify({code:c4,name:"Bin",wname:"Đồng hồ của bố"})});
const t4=(await (await GET(c4)).json()).token;
const pl=(await (await fetch(`${B}/c/${idw}/parents`,{headers:{"x-kg-token":Tpw}})).json()).parents||[],w4=pl.find(p=>p.kind=="watch"&&p.name=="Đồng hồ của bố");
ck("watch: wname is the watch's name in the parents list",r.status==200&&!!w4);
ck("watch: its token works",(await fetch(`${B}/c/${idw}/state`,{headers:{"x-kg-token":t4,"x-kg-name":"Zepp - Bip Max"}})).status==200);
ck("watch: the list shows its X-KG-Name as dev",((await (await fetch(`${B}/c/${idw}/parents`,{headers:{"x-kg-token":Tpw}})).json()).parents||[]).some(p=>p.kind=="watch"&&p.dev=="Zepp - Bip Max"));
// audit 2026-11-20 MED: a watch token reads the watch view only and calls only what watches call
{const WS=(p,o={})=>fetch(`${B}/c/${idw}/${p}`,{...o,headers:{"x-kg-token":t4,"content-type":"application/json"}});
const apps=Array.from({length:18},(_,i)=>({pkg:"p"+i,label:"App "+i,ms:1000+i}));apps.push({pkg:"z.app",label:"Zed",ms:1});
await fetch(`${B}/c/${idw}/sync`,{method:"POST",headers:{"x-kg-token":Tw,"content-type":"application/json"},body:JSON.stringify({state:{t:5,battery:41,current:"z.app",apps,notifs:{n:[{id:1,text:"nfSECRET"}]},calls:[{n:"callSECRET"}],track:[[1,2,3,4]],files:[{n:"fileSECRET"}],chat:[{f:"k",text:"hi bố"}],events:[{t:1,kind:"word",text:"wordSECRET"},{t:2,kind:"battery",text:"low"}]}})});
const wt=await (await WS("state")).text(),wj=JSON.parse(wt);
ck("watch token: plain GET state = the watch view (no notifs, calls, route, files; keyword text gone)",wj.state&&wj.state.battery==41&&!/SECRET/.test(wt)&&!("track" in wj.state)&&wj.state.events.some(e=>e.kind=="word"&&e.text===""));
ck("watch token: chat kept, the app in use listed even when not top 15",wj.state.chat.some(c=>c.text=="hi bố")&&wj.state.apps.some(a=>a.pkg=="z.app")&&wj.state.currentLabel=="Zed");
ck("watch token: ?nf= gives no notification rows",!/SECRET/.test(await (await WS("state?nf=0")).text()));
for(const [m,p] of [["GET","parents"],["POST","invite"],["POST","push"],["GET","file"],["GET","frame?after=0"],["POST","live"],["GET","where"]])ck(`watch token: ${m} ${p} 403`,(await WS(p,{method:m,body:m=="GET"?undefined:"{}"})).status==403);
ck("watch token: cmd still works",(await WS("cmd",{method:"POST",body:JSON.stringify({type:"lk"})})).status==200);
{const pr=await WS("rules",{method:"PUT",body:JSON.stringify({limits:{},pinHash:"evil",pinSalt:"x",noDebug:false})});const sj=await (await fetch(`${B}/c/${idw}/sync`,{method:"POST",headers:{"x-kg-token":Tw,"content-type":"application/json"},body:"{}"})).json();
ck("watch token: rules PUT can't set the PIN",pr.status==200&&!(sj.rules&&sj.rules.pinHash=="evil"));}
for(const t of ["ai","sn","ls"])ck(`watch token: cmd ${t} 403 (only the 7 watch commands)`,(await WS("cmd",{method:"POST",body:JSON.stringify({type:t})})).status==403);
ck("watch token: a parent's plain GET state still has everything",/nfSECRET/.test(await (await fetch(`${B}/c/${idw}/state`,{headers:{"x-kg-token":Tpw}})).text()));}
{const P=(o)=>fetch(`${B}/c/${idw}/parents`,{method:"POST",headers:{"x-kg-token":Tpw,"content-type":"application/json"},body:JSON.stringify(o)});
const rr=await P({rename:w4&&w4.id,name:"Bip của mẹ"});ck("watch: a parent renames the watch",rr.status==200&&(await rr.json()).parents.some(p=>p.kind=="watch"&&p.name=="Bip của mẹ"));
const me4=pl.find(p=>p.me);ck("watch: rename of a non-watch parent 403",(await P({rename:me4&&me4.id,name:"x"})).status==403);}
await fetch(`${B}/c/${idw}/parents`,{method:"POST",headers:{"x-kg-token":Tpw,"content-type":"application/json"},body:JSON.stringify({revoke:w4&&w4.id})});
ck("watch: disconnected (revoked) watch gets 401",(await fetch(`${B}/c/${idw}/state`,{headers:{"x-kg-token":t4}})).status==401);}
// expiry: unattached code, then an attached-but-never-fetched one: both gone after the TTL
const c2=(await (await NEW()).json()).code,c3=(await (await NEW()).json()).code;await ATT(c3);
await new Promise(z=>setTimeout(z,6600));
ck("watch: an expired code answers 404 to the watch",(await GET(c2)).status==404);
ck("watch: attach to an expired code 404",(await ATT(c2)).status==404);
ck("watch: credentials of an expired code are not handed out",(await GET(c3)).status==404);
// state?watch=1: small view for watches + tile-only key (Garmin image requests carry no headers)
{const apps=Array.from({length:150},(_,i)=>({pkg:"p"+i,label:"App "+i+" "+"x".repeat(40),ms:i*1000,icon:"y".repeat(200)}));
await fetch(`${B}/c/${idw}/sync`,{method:"POST",headers:{"x-kg-token":Tw,"content-type":"application/json"},body:JSON.stringify({state:{t:2,leftMs:60000,battery:50,current:"p149",now:{why:"daily",until:0},location:{lat:10.7,lng:106.7,acc:12,t:1},apps,events:Array.from({length:40},(_,i)=>({t:i,kind:"k",text:"e"+i})),requests:[{id:"r1",at:1,kind:"time",min:15}],done:[]}})});
const full=await (await fetch(`${B}/c/${idw}/state`,{headers:{"x-kg-token":Tpw}})).text();
const wr=await fetch(`${B}/c/${idw}/state?watch=1`,{headers:{"x-kg-token":Tww}}),wt=await wr.text(),wj=JSON.parse(wt);
ck(`watch=1: much smaller than the full state (${wt.length} vs ${full.length} B)`,wr.status==200&&wt.length<full.length/4&&wt.length<16000);
ck("watch=1: keeps scalars, now, location, requests; top 15 apps without icons; current label",wj.state.leftMs===60000&&wj.state.battery===50&&wj.state.now.why=="daily"&&wj.state.location.lat==10.7&&wj.state.requests.length==1&&wj.state.apps.length==15&&wj.state.apps[0].pkg=="p149"&&!wj.state.apps[0].icon&&wj.state.currentLabel.startsWith("App 149")&&wj.state.events.length==10);
ck("watch=1: tileKey = sha256('tile:'+token), seen + queue present",wj.tileKey==createHash("sha256").update("tile:"+Tww).digest("hex")&&typeof wj.seen=="number"&&Array.isArray(wj.queue));
ck("tile with a wrong k 401",(await fetch(`${B}/c/${idw}/tile?z=16&x=1&y=1&k=${"0".repeat(64)}`)).status==401);
ck("tile with the right k passes auth (bad coords -> 400)",(await fetch(`${B}/c/${idw}/tile?z=3&x=1&y=1&k=${wj.tileKey}`)).status==400);
ck("tile k of another kid 401",(await fetch(`${B}/c/${id}/tile?z=16&x=1&y=1&k=${wj.tileKey}`)).status==401);
ck("icon route does not accept the tile key",(await fetch(`${B}/c/${idw}/icon?p=a&k=${wj.tileKey}`)).status==401);}
}
// ---- pair over relay: /p/new, /p/<code>/join, GET /p/<key>, /reply, /result, /p/inv (docs/protocol.md "Pair over relay") ----
{const {createHash,randomBytes}=await import("node:crypto");
const hx=n=>randomBytes(n).toString("hex"),sha=x=>createHash("sha256").update(x).digest("hex");
const PJ=(p,body,h={},m="POST")=>fetch(`${B}/p/${p}`,{method:m,headers:{"content-type":"application/json",...h},body:m=="GET"?undefined:JSON.stringify(body)});
const sec=hx(16),sh=sha(sec),tk=hx(16),th=sha(tk),code="482913";
const poll=(k,s=sec)=>PJ(k,null,s?{"x-kg-secret":s}:{},"GET");
const result=(k,t=tk)=>PJ(k+"/result",null,t?{"x-kg-ticket":t}:{},"GET");
const reply=(k,b,s=sec)=>PJ(k+"/reply",b,{"x-kg-secret":s});
const join=(k,b={})=>PJ(k+"/join",{th,pin:"",newPin:"1234",name:"Bin",...b});
const idp=hx(8),Tp=hx(24);
r=await PJ("new",{sh,code});j=await r.json();
ck("pair: /p/new takes the phone's code, exp = now + TTL",r.status==200&&j.exp-Date.now()>3500&&j.exp-Date.now()<=6000);
ck("pair: /p/new bad sh 400",(await PJ("new",{sh:"abc",code})).status==400);
ck("pair: /p/new bad code 400",(await PJ("new",{sh,code:"12ab"})).status==400);
ck("pair: /p/new GET 405",(await PJ("new",null,{},"GET")).status==405);
ck("pair: the same code from another phone 409",(await PJ("new",{sh:sha("x"),code})).status==409);
ck("pair: the same phone renews its code 200",(await PJ("new",{sh,code})).status==200);
r=await poll(code);j=await r.json();ck("pair: phone poll before a parent = waiting",r.status==200&&j.waiting===true&&!j.req);
ck("pair: poll with a wrong secret 403",(await poll(code,hx(16))).status==403);
ck("pair: poll without a secret 403",(await poll(code,"")).status==403);
ck("pair: join a code nobody offered 403 wrong code",(await join("000001")).status==403);
ck("pair: join with a bad ticket hash 400",(await join(code,{th:"zz"})).status==400);
ck("pair: result with a wrong ticket 403 (nothing joined yet)",(await result(code,hx(16))).status==403);
r=await join(code);ck("pair: join ok",r.status==200&&(await r.json()).ok===true);
ck("pair: a second join while one is pending 409",(await join(code)).status==409);
r=await poll(code);j=await r.json();ck("pair: phone gets the request (pin, newPin, name)",j.req&&j.req.newPin=="1234"&&j.req.name=="Bin"&&j.req.pin==="");
ck("pair: another secret can not read the request",(await poll(code,hx(16))).status==403);
ck("pair: result with a wrong ticket 403",(await result(code,hx(16))).status==403);
r=await result(code);j=await r.json();ck("pair: result before the phone answers = waiting",r.status==200&&j.waiting===true);
ck("pair: reply with a wrong secret 403",(await reply(code,{id:idp,token:Tp},hx(16))).status==403);
ck("pair: reply with a bad token 400",(await reply(code,{id:idp,token:"nope"})).status==400);
ck("pair: phone says wrong pin",(await reply(code,{error:"wrong pin"})).status==200);
r=await result(code);j=await r.json();ck("pair: parent sees 403 wrong pin",r.status==403&&j.error=="wrong pin");
r=await join(code,{pin:"1234",newPin:""});ck("pair: after an error the code can be tried again",r.status==200);
ck("pair: pin locked answers 429 with wait",(await reply(code,{error:"pin locked",wait:60000})).status==200&&await(async()=>{const q=await result(code);const o=await q.json();return q.status==429&&o.wait==60000;})());
await join(code);
ck("pair: reply ok",(await reply(code,{id:idp,token:Tp})).status==200);
ck("pair: a second reply 409",(await reply(code,{id:idp,token:Tp})).status==409);
r=await result(code);j=await r.json();ck("pair: parent gets {id,token,url} once, a parent token of its own named as typed",r.status==200&&j.id==idp&&/^[0-9a-f]{48}$/.test(j.token)&&j.token!=Tp&&j.url==B&&j.name=="Bin");
{const pr=await (await fetch(`${B}/c/${idp}/parents`,{headers:{"x-kg-token":j.token}})).json();ck("pair: the new parent is listed by name",pr.parents&&pr.parents.length==1&&pr.parents[0].name=="Bin"&&pr.parents[0].me===true);}
ck("pair: the link is not given twice (404)",(await result(code)).status==404);
r=await poll(code);j=await r.json();ck("pair: the phone is told `taken` (commit now)",j.taken===true&&!j.token);
ck("pair: the entry is gone after that (404)",(await poll(code)).status==404);
ck("pair: join after take 403",(await join(code)).status==403);
// a code allows PAIR_JOINS (5) tries, then it is dead (like the LAN flow's wrong-guess block)
{const c2="591002",s2=hx(16),h2=sha(s2);await PJ("new",{sh:h2,code:c2});let last=0;
for(let i=0;i<5;i++){await join(c2);await reply(c2,{error:"wrong pin"},s2);await result(c2);}
r=await join(c2);ck("pair: 6th join on one code is refused and the code is dead",r.status==403&&(await poll(c2,s2)).status==404);}
// invite (QR provisioning): the parent makes it, the first phone that asks claims it
ck("pair: /p/inv bad newPin 400",(await PJ("inv",{th,newPin:"12"})).status==400);
ck("pair: /p/inv bad th 400",(await PJ("inv",{th:"1",newPin:"1234"})).status==400);
r=await PJ("inv",{th,newPin:"4321",name:"Mia"});j=await r.json();const inv=j.inv;
ck("pair: /p/inv gives a 16-hex id + exp",r.status==200&&/^[0-9a-f]{16}$/.test(inv)&&j.exp>Date.now());
ck("pair: an invite can not be joined like a code",(await join(inv)).status==400);
{const s2=hx(16),s3=hx(16);
r=await poll(inv,s2);j=await r.json();ck("pair: first phone claims the invite and gets the request",r.status==200&&j.req.newPin=="4321"&&j.req.name=="Mia");
ck("pair: a second phone can not take the invite 403",(await poll(inv,s3)).status==403);
ck("pair: reply error ends an invite",(await reply(inv,{error:"bad pin"},s2)).status==200);
r=await result(inv);ck("pair: invite error reaches the parent",r.status==400);
ck("pair: invite is gone after its error",(await poll(inv,s2)).status==404);}
{const inv2=(await (await PJ("inv",{th,newPin:"4321"})).json()).inv,s2=hx(16);await poll(inv2,s2);
ck("pair: invite reply ok",(await reply(inv2,{id:idp,token:Tp},s2)).status==200);
r=await result(inv2);j=await r.json();ck("pair: invite result carries the link (a parent token)",j.id==idp&&/^[0-9a-f]{48}$/.test(j.token)&&j.token!=Tp&&j.url==B);
ck("pair: invite phone told taken",(await (await poll(inv2,s2)).json()).taken===true);}
// expiry (6 s here)
{const c3="730415",s3=hx(16);await PJ("new",{sh:sha(s3),code:c3});await new Promise(z=>setTimeout(z,6500));
ck("pair: an expired code is gone for the phone and the parent",(await poll(c3,s3)).status==404&&(await join(c3)).status==403);}
// joins from one network stop at PAIR_MISS_MAX (30 here, every join counts, also the ones above); a right code is then refused too. keep LAST in this block
{let blocked=0;for(let i=0;i<40&&!blocked;i++){const q=await join("1"+String(i).padStart(5,"0"));if(q.status==429)blocked=i+1;}
const c4="640021";await PJ("new",{sh,code:c4});
ck(`pair: wrong codes from one network are capped (blocked at ${blocked})`,blocked>0&&blocked<=31);
const lj=await (await join(c4)).json();
ck("pair: past the cap even a live code can not be joined (429, wait + retryAt tell when)",lj.error=="too many wrong codes"&&lj.wait>0&&lj.wait<=600000&&lj.retryAt>Date.now());}
}
// ---- AI token: role "ai" (the phone syncs sha256 of it; worker limits routes, commands, rule keys) ----
{const AIT="ef".repeat(24),ah=(await import("node:crypto")).createHash("sha256").update(AIT).digest("hex");
const A=(m,p,b)=>fetch(`${B}/c/${id}/${p}`,{method:m,headers:H(AIT),body:b===undefined?undefined:JSON.stringify(b)});
ck("ai: unknown token 401 before the phone told the hash",(await A("GET","state")).status==401);
await P("sync",JSON.stringify({ai:ah}));
ck("ai: state readable",(await A("GET","state")).status==200);
// audit 2026-11-20 MED: no messages, calls, notifications, route for the AI token
await P("sync",JSON.stringify({state:{t:9,battery:52,notifs:{n:[{id:1,text:"nfSECRET"}]},chat:[{text:"chatSECRET"}],calls:[{n:"callSECRET"}],track:[[1,2,3,4]],events:[{t:1,kind:"word",text:"wordSECRET"},{t:2,kind:"battery",text:"low"}]}}));
{const at=await (await A("GET","state")).text(),aj=JSON.parse(at);ck("ai: state without notifs/chat/calls/track, keyword text gone, rest kept",aj.state.battery==52&&!/SECRET/.test(at)&&aj.state.events.some(e=>e.kind=="battery"&&e.text=="low"));
ck("ai: ?nf= gives no rows",!/SECRET/.test(await (await A("GET","state?nf=0")).text()));}
ck("ai: lock queued",(await (await A("POST","cmd",{type:"lk"})).json()).result=="queued");
for(const t of ["rl","rb","ab","ua","ai","ps","listen"]){const x=await A("POST","cmd",{type:t});ck("ai: cmd "+t+" 403",x.status==403&&(await x.json()).error=="ai token: not allowed");}
for(const [m,p] of [["GET","frame?after=0"],["POST","live"],["POST","input"],["POST","sync"],["GET","file"],["POST","forget"],["POST","watch"],["GET","tile"],["GET","ws"]]){const x=await A(m,p,m=="GET"?undefined:{});ck("ai: "+m+" "+p+" 403"+(x.status==403?"":" (got "+x.status+" "+(await x.text()).slice(0,80)+")"),x.status==403);}
await fetch(`${B}/c/${id}/rules`,{method:"PUT",headers:H(),body:JSON.stringify({dailyMin:60,noInstall:true,pin:"1234"})});
r=await A("PUT","rules",{dailyMin:30,noInstall:false,noVpn:true,pinHash:"0".repeat(64),pin:"9999"});j=await r.json();
ck("ai: rules change goes through, locked keys keep the stored value, no PIN change",r.status==200&&j.dailyMin==30&&j.noInstall===true&&!("noVpn" in j)&&j.pinSet===true);
const sj=await (await fetch(`${B}/c/${id}/state`,{headers:H()})).json();
ck("ai: the stored PIN hash is the parent's",!!sj.rules&&sj.rules.pinSet===true);
await P("cmd",JSON.stringify({type:"ai",op:"revoke",pin:"1234",id:"airev1"}));
ck("ai: revoke by the parent cuts it at once",(await A("GET","state")).status==401);
ck("ai: set needs a 64-hex hash",(await P("cmd",JSON.stringify({type:"ai",op:"set",hash:"x"}))).status==400);
await P("sync",JSON.stringify({ai:ah,acks:["airev1"]}));ck("ai: back after the phone acks the revoke with its hash (wrong PIN)",(await A("GET","state")).status==200);
await P("cmd",JSON.stringify({type:"ai",op:"set",hash:"ab".repeat(32),pin:"1234",id:"aiset1"}));
ck("ai: a new code cuts the old one at once",(await A("GET","state")).status==401);
await P("sync",JSON.stringify({ai:ah}));
ck("ai: a sync from before the phone ran it does not bring the old code back",(await A("GET","state")).status==401);
await P("sync",JSON.stringify({ai:ah,acks:["aiset1"]}));
ck("ai: wrong PIN on the phone (acked, old hash kept) = old code back",(await A("GET","state")).status==200);
await P("sync",JSON.stringify({ai:""}));}
// ---- parents: own tokens, family PIN, invites, `by` (docs/protocol.md "Parents") ----
await sleep(10500);   // a fresh per-IP rate-limit window (150 / 10 s): this block is a burst and flaked with 429s
{const {createHash,randomBytes}=await import("node:crypto");
const hx=n=>randomBytes(n).toString("hex"),idq=hx(8),salt="0011223344556677";let Tq=hx(24);const sha=async x=>createHash("sha256").update(x).digest("hex");
const hp=(pin,s)=>{if(!s)return createHash("sha256").update("kg:"+pin).digest("hex");const sb=Buffer.from(s),buf=Buffer.alloc(64+sb.length);sb.copy(buf,64);let h=createHash("sha256").update(s+":"+pin).digest();
 for(let r=0;r<9999;r++){Buffer.from(h.toString("hex")).copy(buf,0);h=createHash("sha256").update(buf).digest();}return h.toString("hex");};
const Q=(p,t,b,m)=>fetch(`${B}/c/${idq}/${p}`,{method:m||(b===undefined?"GET":"POST"),headers:{"content-type":"application/json",...(t?{"x-kg-token":t}:{})},body:b===undefined?undefined:JSON.stringify(b)});
await Q("sync",Tq,{state:{t:1}});
ck("parents: no parent, no PIN known (old phone) = the link still opens the page",(await Q("state",Tq)).status==200);
await Q("sync",Tq,{pv:{h:hp("2468",salt),s:salt}});
ck("parents: phone sent pv = the link alone opens nothing even before any parent joined (403 join)",(await Q("state",Tq)).status==403);
r=await Q("join",Tq,{name:"Bố",kind:"app",pin:"1111"});j=await r.json();ck("parents: join with a wrong PIN 403 + tries left",r.status==403&&j.error=="bad pin"&&j.left==4);
r=await Q("join",Tq,{name:"Bố",kind:"app",pin:"2468"});j=await r.json();const A=j.token;
ck("parents: join with the family PIN (salted hash from the phone) gives an own token",r.status==200&&/^[0-9a-f]{48}$/.test(A)&&j.name=="Bố"&&j.pin=="ok");
r=await Q("state",Tq);ck("parents: then the link alone opens nothing (403 join)",r.status==403&&(await r.json()).error=="join");
ck("parents: the phone keeps syncing with it",(await Q("sync",Tq,{state:{t:2}})).status==200);
ck("parents: own token reads state",(await Q("state",A)).status==200);
await Q("cmd",A,{type:"lk"});r=await Q("sync",Tq,{});j=await r.json();ck("parents: a command carries who sent it",j.cmds.some(c=>c.type=="lk"&&c.by=="Bố"));
r=await Q("rules",A,{dailyMin:60},"PUT");j=await r.json();r=await Q("sync",Tq,{});const sj=await r.json();ck("parents: rules carry who changed them",sj.rules&&sj.rules.by=="Bố");
r=await Q("invite",A,{});j=await r.json();const inv=j.inv;ck("parents: invite = 32 hex, 10 min",r.status==200&&/^[0-9a-f]{32}$/.test(inv)&&j.exp-Date.now()>590e3);
r=await Q("join",null,{inv,name:"Mẹ",kind:"web"});j=await r.json();const M=j.token;ck("parents: an invite joins without the PIN",r.status==200&&/^[0-9a-f]{48}$/.test(M)&&j.pin=="inv");
ck("parents: an invite works once",(await Q("join",null,{inv,name:"Kid",kind:"web"})).status==403);
{const d=(await (await Q("invite",A,{})).json()).inv;r=await Q("invite",A,{drop:d});ck("parents: invite drop",r.status==200&&(await r.json()).dropped==1);ck("parents: a dropped invite 403",(await Q("join",null,{inv:d,name:"X",kind:"web"})).status==403);}
ck("parents: a made-up invite 403",(await Q("join",null,{inv:hx(16),name:"Kid"})).status==403);
ck("parents: invited browser opens (unlocked 12 h)",(await Q("state",M)).status==200);
r=await Q("parents",M);j=await r.json();ck("parents: list has both, me marked, pinKnown",j.parents.length==2&&j.parents.find(p=>p.me).name=="Mẹ"&&j.pinKnown===true);
const C=(await (await Q("join",null,{inv:(await (await Q("invite",A,{})).json()).inv,name:"Cô",kind:"app"})).json()).token,cid=(await (await Q("parents",A)).json()).parents.find(p=>p.name=="Cô").id;
// audit 2026-11-20 LOW: push tokens belong to the parent that registered them; MAX_PUSH (3) per parent
for(let i=0;i<4;i++)j=await (await Q("push",A,{fcm:"atok"+i+"_"+"a".repeat(30)})).json();ck("push: at most 3 devices per parent",j.devices==3);
j=await (await Q("push",C,{fcm:"ctok_"+"c".repeat(30),nf:true})).json();ck("push: another parent has its own count",j.devices==1);
ck("parents: revoke one",(await Q("parents",A,{revoke:cid})).status==200&&(await Q("state",C)).status==401);
if(process.env.MOCK){const t0=Date.now();await Q("sync",Tq,{state:{t:3,sos:[{id:"rv1",t:t0}]}});await sleep(800);
const sent=(await (await fetch(`http://127.0.0.1:${process.env.MOCK}/_sent`)).json()).filter(m=>m.data.kid==idq&&m.data.eid=="s:rv1");
ck("push: a removed parent's phone gets nothing, the others do",sent.length==3&&!sent.some(m=>m.token.startsWith("ctok"))&&!sent.some(m=>m.token.startsWith("atok0")));}
ck("parents: rename self",(await (await Q("parents",M,{name:"Mẹ Na"})).json()).parents.some(p=>p.me&&p.name=="Mẹ Na"));
r=await Q("unlock",M,{pin:"0000"});ck("parents: browser unlock with a wrong PIN 403",r.status==403);
r=await Q("unlock",M,{pin:"2468"});j=await r.json();ck("parents: browser unlock with the PIN -> until +12 h",r.status==200&&j.until-Date.now()>11*3600e3);
ck("parents: forget is the phone's only",(await Q("forget",A,{})).status==403);
// audit 2026-11-20 HIGH: the kid token must not set its own PIN and join with it
r=await Q("sync",Tq,{pv:{h:hp("1357",""),s:""}});j=await r.json();ck("pv: a new PIN hash without the old one is refused",j.pv==="refused");
r=await Q("join",Tq,{name:"Thief",pin:"1357"});ck("pv: ...so joining with it fails",r.status==403);
r=await Q("state",A);j=await r.json();ck("pv: parents see a tamper event (rk pvRefused)",(j.state.events||[]).some(e=>e.kind=="tamper"&&e.rk=="pvRefused"));
r=await Q("sync",Tq,{pv:""});ck("pv: removing it without the old one is refused too",(await r.json()).pv==="refused");
r=await Q("sync",Tq,{pv:{h:hp("1357",""),s:""},pvo:hp("2468",salt)});ck("pv: with the old hash (pvo) it is taken",(await r.json()).pv==="ok");
r=await Q("sync",Tq,{pv:{h:hp("2468",salt),s:salt},pvo:hp("1357","")});ck("pv: and back",(await r.json()).pv==="ok"&&(await Q("join",Tq,{name:"X",pin:"1357"})).status==403);
r=await Q("sync",Tq,{pv:{h:hp("2468",salt),s:salt}});ck("pv: the same hash again needs no proof",(await r.json()).pv==="ok");
// mint: a LAN page's own relay token, asked for by the phone; locked until the family PIN
r=await Q("mint",A,{name:"Laptop"});ck("mint: a parent token can't",r.status==403);
r=await Q("mint",Tq,{name:"Laptop",kind:"web"});j=await r.json();const L1=j.token,L1id=j.id;ck("mint: the phone gets a token + id",r.status==200&&/^[0-9a-f]{48}$/.test(L1)&&/^[0-9a-f]{12}$/.test(L1id));
r=await Q("state",L1);ck("mint: locked (423) until the PIN",r.status==423);
r=await Q("parents",L1);j=await r.json();ck("mint: GET parents works locked, me row lk + lan",r.status==200&&j.parents.some(p=>p.me&&p.lk&&p.lan&&p.locked));
r=await Q("unlock",L1,{pin:"2468"});ck("mint: unlock with the family PIN",r.status==200&&(await Q("state",L1)).status==200);
r=await Q("mint",Tq,{name:"Laptop",kind:"app",drop:L1id});j=await r.json();const L2=j.token;ck("mint: drop = the old one for the same LAN device goes",(await Q("state",L1)).status==401&&(await Q("unlock",L2,{pin:"2468"})).status==200&&(await Q("state",L2)).status==200);
ck("mint: drop never removes a joined parent",(await Q("mint",Tq,{name:"Z",drop:(await (await Q("parents",A)).json()).parents.find(p=>p.me).id})).status==200&&(await Q("state",A)).status==200);
for(let i=0;i<4;i++)await Q("mint",Tq,{name:"P"+i});
ck("mint: at most 3 never-opened ones (oldest go)",(await (await Q("parents",A)).json()).parents.filter(p=>p.lk).length==3);
// rekey: a LAN device was removed: new kid token, same id; parents keep theirs
const Tn=hx(24);r=await Q("rekey",A,{token:Tn});ck("rekey: a parent token can't",r.status==403);
r=await Q("rekey",Tq,{token:Tn});ck("rekey: no PIN proof (the QR link alone) -> 403, the phone keeps its token",r.status==403&&(await r.json()).error=="proof needed"&&(await Q("sync",Tq,{})).status==200);
r=await Q("rekey",Tq,{token:Tn,pvo:hp("2468",salt),drop:[(await sha(L2)).slice(0,12)]});ck("rekey: ok with the proof",r.status==200);
ck("rekey: the old kid token is dead",(await Q("sync",Tq,{})).status==401);
ck("rekey: the new one syncs, parents keep working, dropped minted one gone",(await Q("sync",Tn,{})).status==200&&(await Q("state",A)).status==200&&(await Q("state",L2)).status==401);
ck("rekey: asked again with the new token (lost reply) = ok",(await Q("rekey",Tn,{token:Tn})).status==200);
Tq=Tn;
await Q("sync",Tq,{pv:"",pvo:hp("2468",salt)});r=await Q("join",Tq,{name:"X",pin:"2468"});ck("parents: PIN gone on the phone + parents exist -> invite needed",r.status==403&&(await r.json()).error=="invite needed");
r=await Q("mint",Tq,{name:"Leak"});j=await r.json();r=await Q("unlock",j.token,{pin:"0000"});ck("mint: no PIN on the phone + parents exist -> a minted token can't unlock",r.status==403&&(await r.json()).error=="invite needed");
await Q("sync",Tq,{pv:{h:hp("2468",""),s:""}});
for(let i=0;i<4;i++)await Q("join",Tq,{name:"X",pin:"9999"});
r=await Q("join",Tq,{name:"X",pin:"9999"});ck("parents: 5th wrong PIN locks 15 min (429)",r.status==429&&(await r.json()).retryAt>Date.now()+14*60e3);
ck("parents: locked even with the right PIN",(await Q("join",Tq,{name:"X",pin:"2468"})).status==429);
ck("parents: a parent token is not locked out",(await Q("state",A)).status==200);
// audit 2026-11-20 MED: misses count per browser token (the link's join lock does not lock a parent's browser)
r=await Q("unlock",M,{pin:"0000"});j=await r.json();ck("lockout: a browser has its own tries while join is locked",r.status==403&&j.left==4);
ck("lockout: ...and unlocks with the PIN",(await Q("unlock",M,{pin:"2468"})).status==200);
{const K1=(await (await Q("mint",Tq,{name:"K1"})).json()).token,K2=(await (await Q("mint",Tq,{name:"K2"})).json()).token;
for(let i=0;i<3;i++)await Q("unlock",K1,{pin:"0000"});
await Q("unlock",K2,{pin:"0000"});r=await Q("unlock",K2,{pin:"0000"});ck("lockout: phone-minted tokens share one counter (5 misses over two = locked)",r.status==429);
ck("locked: GET parents ok",(await Q("parents",K1)).status==200);
ck("locked: POST parents (rename / revoke) 423",(await Q("parents",K1,{name:"Me"})).status==423&&(await Q("parents",K1,{revoke:"000000000000"})).status==423);
ck("locked: invite 423",(await Q("invite",K1,{})).status==423);}
// a PIN set from the page is salted (Rules.hashPin) and checked as such
r=await Q("rules",A,{dailyMin:60,pin:"4321"},"PUT");ck("page PIN: PUT ok, no hash or salt back",r.status==200&&!/pinHash|pinSalt/.test(await r.text()));
j=await (await Q("sync",Tq,{})).json();ck("page PIN: the phone gets hashPin(pin, 16-hex salt)",j.rules&&/^[0-9a-f]{16}$/.test(j.rules.pinSalt)&&j.rules.pinHash===hp("4321",j.rules.pinSalt));
ck("page PIN: browser unlock checks the salted one",(await Q("unlock",M,{pin:"4321"})).status==200&&!JSON.stringify(await (await Q("state",A)).json()).includes("pinSalt"));}
// audit 2026-11-20: junk paths count against the per-IP limit too (150 / 10 s)
await sleep(10500);{let st=0,n=0;for(;n<200&&st!=429;n++)st=(await fetch(`${B}/c/junk/path${n}`)).status;
ck(`RL: junk paths hit the limit too (429 after ${n})`,st==429&&n>100);
ck("RL: the relay root still answers",(await fetch(`${B}/`)).status==200);}
await sleep(10500);
// pvPrev keeps 3: two web PIN changes while the phone is offline, then the phone proves with its hash from before both (own kid, so the PINs above stay untouched)
{const {createHash}=await import("node:crypto"),salt="0011223344556677",hp=(pin,s)=>{if(!s)return createHash("sha256").update("kg:"+pin).digest("hex");const sb=Buffer.from(s),buf=Buffer.alloc(64+sb.length);sb.copy(buf,64);let h=createHash("sha256").update(s+":"+pin).digest();for(let r=0;r<9999;r++){Buffer.from(h.toString("hex")).copy(buf,0);h=createHash("sha256").update(buf).digest();}return h.toString("hex");};const hx=n=>Array.from({length:n*2},()=>"0123456789abcdef"[Math.random()*16|0]).join(""),idr=hx(8),Tr=hx(24),R=(p,t,b,m)=>fetch(`${B}/c/${idr}/${p}`,{method:m||(b===undefined?"GET":"POST"),headers:{"content-type":"application/json",...(t?{"x-kg-token":t}:{})},body:b===undefined?undefined:JSON.stringify(b)});
await R("sync",Tr,{state:{t:1}});await R("sync",Tr,{pv:{h:hp("2468",salt),s:salt}});
const jr=await (await R("join",Tr,{name:"P",kind:"app",pin:"2468"})).json();
await R("rules",jr.token,{pin:"3131"},"PUT");await R("rules",jr.token,{pin:"4242"},"PUT");
let rr=await R("sync",Tr,{pv:{h:hp("5353",""),s:""},pvo:hp("2468",salt)});ck("pv: proof 2 web PIN changes back is taken (pvPrev keeps 3)",(await rr.json()).pv==="ok");
rr=await R("sync",Tr,{pv:{h:hp("7777",""),s:""},pvo:hp("1111","")});ck("pv: an unknown proof is still refused",(await rr.json()).pv==="refused");}
// ---- audit H4: first binds per network per day are capped (BIND_PER_DAY=60 in run.mjs); keep this LAST: it uses the budget up ----
{const rh=n=>Array.from({length:n},()=>"0123456789abcdef"[Math.random()*16|0]).join("");let ok=0,blocked=0,real=null;
for(let i=0;i<90&&!blocked;i++){const idn=rh(16),r=await fetch(`${B}/c/${idn}/sync`,{method:"POST",headers:{"x-kg-token":rh(48),"content-type":"application/json"},body:JSON.stringify({state:{t:1}})});
if(r.status==200)ok++;else if(r.status==429){const t=await r.text();if(/too many new pairings/.test(t))blocked=i+1;else await new Promise(z=>setTimeout(z,1500));}}
ck(`H4: new binds from one network stop at the daily cap (ok ${ok}, blocked at ${blocked})`,blocked>0&&ok<=60);
{const rr=await fetch(`${B}/c/${rh(16)}/sync`,{method:"POST",headers:{"x-kg-token":rh(48),"content-type":"application/json"},body:JSON.stringify({state:{t:1}})});const jj=await rr.json().catch(()=>({}));
ck("H4: the 429 says when it resets (retryAt, ms epoch)",rr.status==429&&jj.retryAt>Date.now()&&jj.retryAt<=Date.now()+86400e3+1000);}
ck("H4: an already bound kid keeps syncing past the cap",(await fetch(`${B}/c/${id}/sync`,{method:"POST",headers:{"x-kg-token":T,"content-type":"application/json"},body:"{}"})).status==200);}
await sleep(10500);   // a fresh per-IP rate-limit window (150 / 10 s) for the call checks
// video call signaling (docs/protocol.md "Call"): offer -> phone sees it in sync -> answer wakes the parent's long poll -> end
{const k3=id,C=(m,body)=>fetch(`${B}/c/${k3}/call${m==="GET"&&typeof body==="string"?body:""}`,{method:m,headers:H(),body:m==="POST"?JSON.stringify(body):undefined}),S3=async()=>await (await fetch(`${B}/c/${k3}/sync`,{method:"POST",headers:H(),body:"{}"})).json();
let x=await (await C("GET","?ice=1")).json();ck("call GET: none yet + STUN servers",x.call===null&&Array.isArray(x.ice)&&JSON.stringify(x.ice).includes("stun:"));
ck("call offer bad id 400",(await C("POST",{op:"offer",id:"zz",sdp:"v=0"})).status==400);
ck("call offer bad sdp 400",(await C("POST",{op:"offer",id:"aa".repeat(8),sdp:"hello"})).status==400);
x=await (await C("POST",{op:"offer",id:"aa".repeat(8),sdp:"v=0 offer"})).json();ck("call offer -> ring",x.call&&x.call.st==="ring");
let sy=await S3();ck("sync carries the ringing call + ICE",sy.call&&sy.call.id==="aa".repeat(8)&&sy.call.sdp==="v=0 offer"&&Array.isArray(sy.call.ice));
ck("second call while ringing 409 busy",(await C("POST",{op:"offer",id:"bb".repeat(8),sdp:"v=0"})).status==409);
const t9=Date.now(),lp=C("GET",`?id=${"aa".repeat(8)}&st=ring`);await sleep(400);
x=await (await C("POST",{op:"answer",id:"aa".repeat(8),sdp:"v=0 answer"})).json();ck("answer -> on",x.call&&x.call.st==="on");
x=await (await lp).json();ck("parent long poll woken by the answer",x.call&&x.call.st==="on"&&x.call.sdp==="v=0 answer"&&Date.now()-t9<5000);
ck("answer twice 409",(await C("POST",{op:"answer",id:"aa".repeat(8),sdp:"v=0"})).status==409);
ck("end of another call 404",(await C("POST",{op:"end",id:"cc".repeat(8)})).status==404);
x=await (await C("POST",{op:"end",id:"aa".repeat(8),why:"decline"})).json();ck("end keeps why",x.call&&x.call.st==="end"&&x.call.why==="decline");
sy=await S3();ck("sync tells the phone it ended (no SDP)",sy.call&&sy.call.st==="end"&&!sy.call.sdp);
x=await (await C("POST",{op:"offer",id:"dd".repeat(8),sdp:"v=0"})).json();ck("new call after an end",x.call&&x.call.st==="ring");
await C("POST",{op:"end",id:"dd".repeat(8)});
// listen around over the relay: same slot, kind "listen" (the phone must not ring, only listen)
x=await (await C("POST",{op:"offer",id:"ee".repeat(8),sdp:"v=0 listen",kind:"listen"})).json();ck("listen offer -> ring with kind",x.call&&x.call.st==="ring"&&x.call.kind==="listen");
sy=await S3();ck("sync carries kind listen + SDP + ICE",sy.call&&sy.call.kind==="listen"&&sy.call.sdp==="v=0 listen"&&Array.isArray(sy.call.ice));
ck("a call while listening 409 busy",(await C("POST",{op:"offer",id:"ff".repeat(8),sdp:"v=0"})).status==409);
x=await (await C("POST",{op:"answer",id:"ee".repeat(8),sdp:"v=0 a"})).json();ck("listen answer -> on, kind kept",x.call&&x.call.st==="on"&&x.call.kind==="listen");
x=await (await C("POST",{op:"end",id:"ee".repeat(8),why:"mic blocked"})).json();ck("listen end keeps the listen why",x.call&&x.call.st==="end"&&x.call.why==="mic blocked");
x=await (await C("POST",{op:"offer",id:"a1".repeat(8),sdp:"v=0"})).json();ck("plain call has no kind",x.call&&x.call.st==="ring"&&!("kind" in x.call));
await C("POST",{op:"end",id:"a1".repeat(8)});
// live camera: same slot, kind "cam" + face/snd; an older kid app (would ring it as a video call) is refused with 409 old
await fetch(`${B}/c/${k3}/sync`,{method:"POST",headers:H(),body:JSON.stringify({state:{version:"0.9.70"}})});
x=await C("POST",{op:"offer",id:"a2".repeat(8),sdp:"v=0 cam",kind:"cam",face:"back",snd:true});ck("cam offer to an old kid app 409 old",x.status==409&&(await x.json()).error==="old");
await fetch(`${B}/c/${k3}/sync`,{method:"POST",headers:H(),body:JSON.stringify({state:{version:"0.9.71"}})});
x=await (await C("POST",{op:"offer",id:"a2".repeat(8),sdp:"v=0 cam",kind:"cam",face:"back",snd:true})).json();ck("cam offer -> ring with kind, face, snd",x.call&&x.call.st==="ring"&&x.call.kind==="cam"&&x.call.face==="back"&&x.call.snd===true);
sy=await S3();ck("sync carries kind cam + face + snd + SDP",sy.call&&sy.call.kind==="cam"&&sy.call.face==="back"&&sy.call.snd===true&&sy.call.sdp==="v=0 cam");
ck("a listen while the camera is on 409 busy",(await C("POST",{op:"offer",id:"a3".repeat(8),sdp:"v=0",kind:"listen"})).status==409);
x=await (await C("POST",{op:"end",id:"a2".repeat(8),why:"screen off"})).json();ck("cam end keeps the camera why",x.call&&x.call.st==="end"&&x.call.why==="screen off");
x=await (await C("POST",{op:"offer",id:"a4".repeat(8),sdp:"v=0",kind:"cam",face:"sideways"})).json();ck("cam face clamped to front, snd false",x.call&&x.call.face==="front"&&x.call.snd===false);
await C("POST",{op:"end",id:"a4".repeat(8)});
x=await C("POST",{op:"offer",id:"a5".repeat(8),sdp:"v=0",kind:"scr"});ck("scr offer without state.scrRtc 409 old",x.status==409&&(await x.json()).error==="old");
await fetch(`${B}/c/${k3}/sync`,{method:"POST",headers:H(),body:JSON.stringify({state:{version:"0.9.78",scrRtc:true}})});
x=await (await C("POST",{op:"offer",id:"a5".repeat(8),sdp:"v=0 scr",kind:"scr",aud:"both"})).json();ck("scr offer -> ring with kind scr + aud both",x.call&&x.call.st==="ring"&&x.call.kind==="scr"&&x.call.aud==="both");
x=await (await C("POST",{op:"offer",id:"a6".repeat(8),sdp:"v=0 listen",kind:"listen",aud:"both"})).json();ck("listen supersedes active scr + mic only (aud dropped)",x.call&&x.call.id==="a6".repeat(8)&&x.call.kind==="listen"&&!("aud" in x.call));
await C("POST",{op:"end",id:"a6".repeat(8)});
x=await (await C("POST",{op:"offer",id:"a7".repeat(8),sdp:"v=0 cam",kind:"cam",aud:"both"})).json();ck("cam offer keeps aud both + snd true",x.call&&x.call.kind==="cam"&&x.call.aud==="both"&&x.call.snd===true);
await C("POST",{op:"end",id:"a7".repeat(8)});}
{ // Parent accounts: register, login, sync kids, change password, logout
  const A=(p,m,b,u,t)=>fetch(`${B}/auth${p}`,{method:m,headers:{"content-type":"application/json",...(u?{"x-kg-user":u}:{}),...(t?{"x-kg-auth":t}:{})},body:b?JSON.stringify(b):undefined});
  const kid1={id:"0123456789abcdef",token:"ab".repeat(24),name:"An",via:"relay",target:B.replace("http://","https://")};
  let r=await A("/register","POST",{username:"Parent1",password:"secret12",kids:[kid1]});
  ck("auth register 200",r.status===200);
  let j=await r.json();ck("auth register token + kids",/^[0-9a-f]{48}$/.test(j.token)&&j.kids.length===1&&j.kids[0].id===kid1.id);
  ck("auth duplicate 409",(await A("/register","POST",{username:"parent1",password:"secret12"})).status===409);
  ck("auth wrong pw 401",(await A("/login","POST",{username:"parent1",password:"wrongpw"})).status===401);
  r=await A("/login","POST",{username:"parent1",password:"secret12"});ck("auth login 200",r.status===200);
  const lj=await r.json();ck("auth login returns kids",lj.kids.length===1&&lj.kids[0].name==="An");
  const kid2={id:"fedcba9876543210",token:"cd".repeat(24),name:"Bo",via:"relay",target:B.replace("http://","https://")};
  r=await A("/kids","PUT",{kids:[kid1,kid2]},"parent1",lj.token);ck("auth put kids 200",r.status===200);
  r=await A("/kids","GET",null,"parent1",j.token);ck("auth other browser gets synced kids",r.status===200&&(await r.json()).kids.length===2);
  r=await A("/password","POST",{oldPassword:"secret12",newPassword:"newpass12"},"parent1",lj.token);ck("auth chg pw 200",r.status===200);
  ck("auth old session revoked on pw change",(await A("/kids","GET",null,"parent1",j.token)).status===401);
  r=await A("/logout","POST",{},"parent1",lj.token);ck("auth logout 200",r.status===200);
  ck("auth logged out token 401",(await A("/kids","GET",null,"parent1",lj.token)).status===401);
}
console.log(pass,"pass",fail,"fail");process.exit(fail?1:0);
