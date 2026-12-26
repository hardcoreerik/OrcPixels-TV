package com.oregonradiocompany.orcpixelstv.setup

/** The setup page: plain HTML + inline JS, no external resources. All dynamic text is set with textContent. */
object SetupPage {
    val HTML: String = """
<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>OrcPixels TV setup</title>
<style>
body{margin:0;background:#0b100e;color:#dfeee5;font:15px/1.4 system-ui,sans-serif}
header{padding:14px 18px;border-bottom:1px solid #1f3a2a;display:flex;justify-content:space-between;align-items:center}
h1{margin:0;font-size:18px;color:#28d25a;letter-spacing:1px}
h2{font-size:15px;color:#9ad6b0;margin:18px 0 8px}
main{max-width:980px;margin:0 auto;padding:10px 18px 40px}
.card{background:#111a15;border:1px solid #1f3a2a;border-radius:10px;padding:12px 14px;margin:12px 0}
button{background:#17301f;color:#dfeee5;border:1px solid #2b5a3b;border-radius:6px;padding:6px 10px;cursor:pointer;font:inherit}
button:hover{border-color:#28d25a} button.primary{background:#1f6b3a;border-color:#28d25a}
input[type=number]{width:70px} input,select{background:#0b100e;color:#dfeee5;border:1px solid #2b5a3b;border-radius:6px;padding:5px}
table{width:100%;border-collapse:collapse} td{padding:4px 6px;border-bottom:1px solid #18261e;vertical-align:middle}
td.t{width:60%} .muted{color:#7f9a8a;font-size:13px} .err{color:#ff8a7a} .ok{color:#7df0a0}
.grp{margin:8px 0 2px;color:#ffd166;font-weight:600} .lib{max-height:420px;overflow:auto}
.lib div.row{display:flex;justify-content:space-between;align-items:center;padding:3px 4px;border-bottom:1px solid #16221b}
.hidden{display:none}
</style></head><body>
<header><h1>ORCPIXELS TV SETUP</h1><span id="who" class="muted"></span></header>
<main>
<div id="login" class="card">
  <h2>Log in</h2>
  <p class="muted">Open the OrcPixels menu on the TV (press OK on the remote). Type the 6-digit PIN shown there. The PIN changes after each login.</p>
  <input id="pin" inputmode="numeric" maxlength="6" placeholder="PIN" autocomplete="off">
  <button class="primary" id="loginBtn">Log in</button> <span id="loginMsg" class="err"></span>
</div>
<div id="app" class="hidden">
  <div class="card"><div id="status" class="muted"></div>
    <div style="margin-top:8px"><button id="prevBtn">Previous</button> <button id="pauseBtn">Pause / resume</button> <button id="nextBtn">Next</button> <button id="logoutBtn" style="float:right">Log out</button></div></div>
  <div class="card"><h2>Mode</h2>
    <label><input type="radio" name="mode" value="standalone"> Standalone: the TV plays its own rotation (no PC needed)</label><br>
    <label><input type="radio" name="mode" value="lan"> PC over LAN: show what the OrcPixels PC sends, and play the rotation when the PC is quiet</label><br>
    <button id="modeBtn" class="primary" style="margin-top:8px">Save mode</button> <span id="modeMsg"></span></div>
  <div class="card"><h2>Rotation</h2>
    <label><input type="checkbox" id="shuffle"> Shuffle</label>
    &nbsp; Default seconds <input type="number" id="defSecs" min="5" max="3600">
    <table id="items"></table>
    <div style="margin-top:8px"><button id="saveBtn" class="primary">Save rotation</button> <button id="reloadBtn">Undo changes</button> <span id="saveMsg"></span></div></div>
  <div class="card"><h2>Add screens</h2>
    <input id="filter" placeholder="Filter" style="width:240px">
    <div id="lib" class="lib"></div></div>
  <div class="card"><h2>Accounts and tokens</h2>
    <p class="muted" id="secrets">Nothing to set up yet. A later update adds fields here for services that need a key. Keys you save stay on the TV, encrypted, and are never shown again.</p></div>
</div>
</main>
<script>
(function(){
var token=sessionStorage.getItem('opx_setup')||'';
var state=null, items=[], names={};
function el(id){return document.getElementById(id)}
function api(method,path,body){
  var o={method:method,headers:{}};
  if(token){o.headers['Authorization']='Bearer '+token}
  if(body!==undefined){o.headers['Content-Type']='application/json';o.body=JSON.stringify(body)}
  return fetch(path,o).then(function(r){return r.json().then(function(j){if(r.status===401){logout(true)} return {ok:r.ok,status:r.status,json:j}})});
}
function msg(id,text,ok){var e=el(id);e.textContent=text;e.className=ok?'ok':'err'}
function logout(silent){token='';sessionStorage.removeItem('opx_setup');el('app').className='hidden';el('login').className='card';if(!silent)msg('loginMsg','Logged out',true)}
el('loginBtn').onclick=function(){
  api('POST','/api/setup/login',{pin:el('pin').value.trim()}).then(function(r){
    if(r.ok){token=r.json.token;sessionStorage.setItem('opx_setup',token);el('pin').value='';load()}
    else msg('loginMsg',r.json.error||'Login failed',false)});
};
el('pin').onkeydown=function(e){if(e.key==='Enter')el('loginBtn').onclick()};
el('logoutBtn').onclick=function(){api('POST','/api/setup/logout',{}).then(function(){logout(false)})};
function load(){
  api('GET','/api/setup/state').then(function(r){
    if(!r.ok)return;
    state=r.json; names={};
    state.screens.forEach(function(s){names[s.id]=s});
    items=state.playlist.items.map(function(i){return {screen:i.screen,seconds:i.seconds}});
    el('shuffle').checked=!!state.playlist.shuffle; el('defSecs').value=state.playlist.default_seconds;
    Array.prototype.forEach.call(document.getElementsByName('mode'),function(x){x.checked=(x.value===state.mode)});
    el('login').className='hidden'; el('app').className='';
    var s=state.status||{};
    el('status').textContent='Version '+(s.version||'?')+'  |  '+(s.width||'?')+'x'+(s.height||'?')+'  |  mode '+state.mode+'  |  now showing: '+(s.showing||'-')+(s.paused?' (paused)':'');
    el('who').textContent=(s.name||'');
    renderItems(); renderLib();
  });
}
function renderItems(){
  var t=el('items'); t.textContent='';
  items.forEach(function(it,idx){
    var tr=document.createElement('tr');
    var td=document.createElement('td'); td.className='t';
    var s=names[it.screen]; td.textContent=(s?s.title:it.screen);
    var sm=document.createElement('div'); sm.className='muted'; sm.textContent=it.screen; td.appendChild(sm); tr.appendChild(td);
    var td2=document.createElement('td'); var inp=document.createElement('input'); inp.type='number'; inp.min=5; inp.max=3600; inp.value=it.seconds;
    inp.onchange=function(){it.seconds=parseInt(inp.value,10)||state.playlist.default_seconds}; td2.appendChild(inp); td2.appendChild(document.createTextNode(' s')); tr.appendChild(td2);
    var td3=document.createElement('td');
    [['Up',-1],['Down',1]].forEach(function(b){var bt=document.createElement('button');bt.textContent=b[0];bt.onclick=function(){var j=idx+b[1];if(j<0||j>=items.length)return;var x=items[idx];items[idx]=items[j];items[j]=x;renderItems()};td3.appendChild(bt);td3.appendChild(document.createTextNode(' '))});
    var rm=document.createElement('button'); rm.textContent='Remove'; rm.onclick=function(){items.splice(idx,1);renderItems()}; td3.appendChild(rm);
    var sh=document.createElement('button'); sh.textContent='Show now'; sh.style.marginLeft='6px'; sh.onclick=function(){api('POST','/api/setup/rotation',{action:'show',screen:it.screen}).then(function(r){msg('saveMsg',r.ok?'Showing it now':(r.json.error||'Save the rotation first'),r.ok)})}; td3.appendChild(sh);
    tr.appendChild(td3); t.appendChild(tr);
  });
}
function renderLib(){
  var f=el('filter').value.toLowerCase(), box=el('lib'), last=null; box.textContent='';
  state.screens.forEach(function(s){
    if(f && (s.title+' '+s.id+' '+s.group).toLowerCase().indexOf(f)<0)return;
    if(s.group!==last){var g=document.createElement('div');g.className='grp';g.textContent=s.group;box.appendChild(g);last=s.group}
    var row=document.createElement('div'); row.className='row';
    var sp=document.createElement('span'); sp.textContent=s.title; var sm=document.createElement('span'); sm.className='muted'; sm.textContent='  '+s.id; sp.appendChild(sm);
    var b=document.createElement('button'); b.textContent='Add';
    b.onclick=function(){items.push({screen:s.id,seconds:parseInt(el('defSecs').value,10)||25});renderItems();msg('saveMsg','Added '+s.title+' (not saved yet)',true)};
    row.appendChild(sp); row.appendChild(b); box.appendChild(row);
  });
}
el('filter').oninput=function(){if(state)renderLib()};
el('saveBtn').onclick=function(){
  var body={schema:1,shuffle:el('shuffle').checked,default_seconds:parseInt(el('defSecs').value,10)||25,items:items};
  api('POST','/api/setup/playlist',body).then(function(r){
    if(r.ok){msg('saveMsg','Saved. The TV is playing the new rotation.'+(r.json.dropped.length?' Skipped unknown: '+r.json.dropped.join(', '):''),true);load()}
    else msg('saveMsg',r.json.error||'Save failed',false)});
};
el('reloadBtn').onclick=load;
el('modeBtn').onclick=function(){
  var m=null; Array.prototype.forEach.call(document.getElementsByName('mode'),function(x){if(x.checked)m=x.value});
  api('POST','/api/setup/mode',{mode:m}).then(function(r){msg('modeMsg',r.ok?'Saved':(r.json.error||'Failed'),r.ok);if(r.ok)load()});
};
function rot(a){api('POST','/api/setup/rotation',{action:a}).then(function(){setTimeout(load,300)})}
el('prevBtn').onclick=function(){rot('prev')}; el('nextBtn').onclick=function(){rot('next')};
el('pauseBtn').onclick=function(){rot(state&&state.status&&state.status.paused?'resume':'pause')};
if(token)load();
})();
</script></body></html>
""".trim()
}
