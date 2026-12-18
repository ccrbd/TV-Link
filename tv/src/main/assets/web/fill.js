// For channel pages: the biggest video on the page fills the screen, with sound, above everything else.
// Done by styling (not the full screen button), which pages cannot refuse. Can be updated without a new app (see Content.kt).
(function(){
function fill(){
var vs = document.querySelectorAll('video'), v = null, a = -1;
for (var i = 0; i < vs.length; i++) { var r = vs[i].getBoundingClientRect(), s = r.width * r.height + (vs[i].readyState > 0 ? 1e7 : 0); if (s > a) { a = s; v = vs[i] } }
if (!v) return;
if (!document.getElementById('__tvfill')) { var st = document.createElement('style'); st.id = '__tvfill';
  st.textContent = 'html,body{overflow:hidden!important;background:#000!important} body *{visibility:hidden!important} video[data-tvfill]{visibility:visible!important}';
  (document.head || document.documentElement).appendChild(st) }
var old = document.querySelectorAll('video[data-tvfill]'); for (var j = 0; j < old.length; j++) if (old[j] !== v) old[j].removeAttribute('data-tvfill');
v.setAttribute('data-tvfill', '1');
function set(e, k, val) { e.style.setProperty(k, val, 'important') }
for (var e = v.parentElement; e && e !== document.documentElement; e = e.parentElement) { set(e, 'transform', 'none'); set(e, 'filter', 'none'); set(e, 'contain', 'none'); set(e, 'z-index', 'auto'); set(e, 'opacity', '1') }
var css = {position: 'fixed', top: '0', left: '0', right: '0', bottom: '0', width: '100vw', height: '100vh', 'max-width': 'none', 'max-height': 'none', margin: '0', 'z-index': '2147483647', background: '#000', 'object-fit': 'contain'};
for (var k in css) set(v, k, css[k]);
if (v.muted) v.muted = false; if (v.volume < 1) v.volume = 1;
if (v.paused) { var p = v.play(); if (p && p.catch) p.catch(function(){}) }
}
fill(); if (!window.__tvfillTimer) window.__tvfillTimer = setInterval(fill, 3000);
})();
