#!/usr/bin/env python3
"""Live dashboard for the sync-software growth run (127.0.0.1 only; the page redraws every 5 s).

  dashboard.py [--port 8767] [--log ...] [--start ...] [--stream ...] [--exit-file ...]
Reads run/evaluations.jsonl, start.json, stream.jsonl and run.exit.
"""
import argparse
import json
import os
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import config  # noqa: E402

RUN = str(config.RUN)
PATHS = {"log": f"{RUN}/evaluations.jsonl", "start": f"{RUN}/start.json",
         "stream": f"{RUN}/stream.jsonl", "exit": f"{RUN}/run.exit"}
_turns_cache = {"key": None, "turns": 0}


def read_jsonl(path):
    out = []
    try:
        with open(path, errors="replace") as f:
            for line in f:
                try:
                    d = json.loads(line)
                except json.JSONDecodeError:
                    continue
                if isinstance(d, dict):
                    out.append(d)
    except OSError:
        pass
    return out


def slim(e):
    """Drop the per-check rows (large, unused by the page) and keep the first failing names."""
    a = e.get("acceptance")
    if isinstance(a, dict) and isinstance(a.get("sets"), dict):
        sets = {}
        for name, s in a["sets"].items():
            if isinstance(s, dict):
                s = {k: v for k, v in s.items() if k != "rows"}
                if isinstance(s.get("failing"), list):
                    s["failing_count"] = len(s["failing"])
                    s["failing"] = s["failing"][:3]
            sets[name] = s
        e = dict(e, acceptance=dict(a, sets=sets))
    if isinstance(a, dict) and isinstance(a.get("compile_error"), str):
        e = dict(e, acceptance=dict(e["acceptance"], compile_error=a["compile_error"][:300]))
    return e


def assistant_turns(path):
    try:
        st = os.stat(path)
    except OSError:
        return 0
    key = (st.st_size, st.st_mtime_ns)
    if _turns_cache["key"] != key:
        ids, anon = set(), 0
        for d in read_jsonl(path):
            if d.get("type") == "assistant":
                mid = (d.get("message") or {}).get("id")
                if mid:
                    ids.add(mid)
                else:
                    anon += 1
        _turns_cache.update(key=key, turns=len(ids) + anon)
    return _turns_cache["turns"]


def data():
    evals = [slim(e) for e in read_jsonl(PATHS["log"]) if isinstance(e.get("t"), (int, float))]
    start = None
    try:
        with open(PATHS["start"]) as f:
            start = json.load(f).get("t")
    except (OSError, json.JSONDecodeError, AttributeError):
        pass
    return {"evals": evals, "start": start, "now": time.time(),
            "turns": assistant_turns(PATHS["stream"]), "done": os.path.exists(PATHS["exit"])}


PAGE = r"""<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><title>sync-software: Haiku 5.5 grows a 4-system glue against real servers</title>
<style>
:root{color-scheme:dark;--surface:#191919;--text:#efefef;--text2:#9c9c9c;--grid:#383838;--s1:#338ced;--s2:#e76624;--s3:#00a888;--s4:#9887ef;--nodata:#262626}
body{margin:0;padding:18px 26px;background:var(--surface);color:var(--text);font:14px/1.4 -apple-system,system-ui,sans-serif}
h1{font-size:18px;margin:0 0 4px} .sub{color:var(--text2);margin-bottom:12px}
.tiles{display:flex;flex-wrap:wrap;gap:12px 30px;margin:6px 0 12px} .tile .v{font-size:24px;font-weight:600} .tile .k{color:var(--text2);font-size:12px}
.row{display:flex;gap:22px} .col{flex:1;min-width:0} .ttl{font-weight:600;font-size:13px;margin:10px 0 2px}
.legend{display:flex;flex-wrap:wrap;gap:4px 16px;color:var(--text2);font-size:12px} .sw{display:inline-block;width:18px;height:0;border-top:3px solid;vertical-align:middle;margin-right:6px}
svg text{fill:var(--text2);font-size:11px}
table{border-collapse:collapse;font-size:12px;margin-top:8px} td,th{border-bottom:1px solid var(--grid);padding:3px 7px;text-align:left}
th{color:var(--text2);font-weight:500}
#matrix td,#matrix th{text-align:center;border:none;padding:2px}
#matrix th.src{text-align:right;padding-right:8px}
#matrix td.c{width:92px;height:40px;border-radius:5px;font-size:14px;font-weight:600;color:var(--text)}
#matrix td.nd{background:repeating-linear-gradient(45deg,var(--nodata),var(--nodata) 5px,#191919 5px,#191919 10px);color:var(--text2);font-weight:400;outline:1px dashed #555555;outline-offset:-3px}
.scale{display:flex;align-items:center;gap:6px;color:var(--text2);font-size:12px;margin-top:6px}
.scale .bar{width:140px;height:10px;border-radius:3px}
.scale .ndsw{display:inline-block;width:22px;height:12px;background:repeating-linear-gradient(45deg,var(--nodata),var(--nodata) 3px,#191919 3px,#191919 6px);outline:1px dashed #555555}
.mono{font-family:ui-monospace,Menlo,monospace;font-size:11px}
#tip{position:fixed;pointer-events:none;background:var(--surface);border:1px solid var(--grid);padding:6px 8px;border-radius:6px;font-size:12px;display:none;box-shadow:0 2px 8px rgba(0,0,0,.5)}
</style></head><body>
<h1>sync-software: Haiku 5.5 grows a 4-system glue against real servers</h1>
<div class="sub" id="status">loading…</div>
<div class="tiles">
 <div class="tile"><div class="v" id="tMin">–</div><div class="k">minutes since start</div></div>
 <div class="tile"><div class="v" id="tRun">–</div><div class="k">run state · assistant turns</div></div>
 <div class="tile"><div class="v" id="tF">–</div><div class="k">feedback checks passed</div></div>
 <div class="tile"><div class="v" id="tH">–</div><div class="k">held-out checks passed</div></div>
 <div class="tile"><div class="v" id="tCells">–</div><div class="k">held-out cells fully good (of 24)</div></div>
 <div class="tile"><div class="v" id="tC">–</div><div class="k">coverage of own tests</div></div>
 <div class="tile"><div class="v" id="tM">–</div><div class="k">mutation score</div></div>
 <div class="tile"><div class="v" id="tT">–</div><div class="k">own tests</div></div>
 <div class="tile"><div class="v" id="tS">–</div><div class="k">size (statements)</div></div>
 <div class="tile"><div class="v" id="tK">–</div><div class="k">classes</div></div>
</div>
<div class="row">
 <div class="col"><div class="ttl">Hidden verifier: checks that pass (%)</div>
  <div class="legend"><span><span class="sw" style="border-color:var(--s1)"></span>feedback set (agent sees names)</span><span><span class="sw" style="border-color:var(--s2);border-top-style:dashed"></span>held-out set (agent never sees)</span></div>
  <svg id="checks" width="100%" height="260"></svg></div>
 <div class="col"><div class="ttl">Own tests: coverage and mutation score (%)</div>
  <div class="legend"><span><span class="sw" style="border-color:var(--s3)"></span>coverage</span><span><span class="sw" style="border-color:var(--s4);border-top-style:dashed"></span>mutation score</span></div>
  <svg id="quality" width="100%" height="260"></svg></div>
</div>
<div class="row">
 <div class="col" style="flex:0 0 auto"><div class="ttl" id="mttl">Route matrix: source (row) → sink (column)</div>
  <table id="matrix"></table>
  <div class="scale"><span>0</span><span class="bar" id="scalebar"></span><span>all checks pass</span><span style="margin-left:14px" class="ndsw"></span><span>no data (cell not in this set)</span></div></div>
 <div class="col"><div class="ttl" id="gttl">Groups</div><table id="groups"></table></div>
</div>
<div class="row">
 <div class="col"><div class="ttl">Code-quality losses (points, lower is better)</div>
  <div class="legend" id="cqleg"></div>
  <svg id="cq" width="100%" height="250"></svg></div>
 <div class="col"><div class="row">
  <div class="col"><div class="ttl">Size: main statements</div>
   <div class="legend"><span><span class="sw" style="border-color:var(--s1)"></span>statements</span></div>
   <svg id="size" width="100%" height="250"></svg></div>
  <div class="col"><div class="ttl">Size: class count</div>
   <div class="legend"><span><span class="sw" style="border-color:var(--s4)"></span>classes</span></div>
   <svg id="classes" width="100%" height="250"></svg></div>
 </div></div>
</div>
<div class="ttl">Last 12 evaluations (newest first)</div><table id="evals"></table>
<div id="tip"></div>
<script>
const css=n=>getComputedStyle(document.documentElement).getPropertyValue(n).trim(); const NS="http://www.w3.org/2000/svg";
function el(t,a,p){const e=document.createElementNS(NS,t);for(const k in a)e.setAttribute(k,a[k]);p.appendChild(e);return e;}
const esc=s=>String(s).replace(/[&<>"]/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;"}[c]));
const tip=document.getElementById("tip");
const SOURCES=["kafka","nats","postgres","couchbase"], SINKS=["kafka","nats","postgres.append","postgres.apply","couchbase.append","couchbase.apply"];
// fixed colour (and dash) per code-quality key, never by order of appearance
const CQ={cyclomatic:["#338ced",""],cognitive:["#e76624",""],class_complexity:["#00a888",""],god_class:["#9887ef",""],readability:["#e0589a",""],naming:["#c9a227",""],loud_failures:["#2bb8c6",""],
 vendor_mixing:["#338ced","6 4"],duplication:["#e76624","6 4"],resource_leaks:["#00a888","6 4"],unbounded_state:["#9887ef","6 4"],randomness:["#e0589a","6 4"],package_structure:["#c9a227","2 3"]};
// 1-2-5 step that gives about n intervals over span
function nice(span,n){const raw=Math.max(span,1e-9)/n,mag=Math.pow(10,Math.floor(Math.log10(raw)));return [1,2,5,10].map(f=>f*mag).find(f=>f>=raw-1e-12);}
function chart(svg,series,o){svg.innerHTML="";const W=svg.clientWidth,H=+svg.getAttribute("height"),m={l:44,r:o.noLabel?16:56,t:10,b:28};
 if(W<=0)return;
 const x1=Math.max(o.now||1,1,...series.flatMap(s=>s.pts.map(p=>p.x)));
 const ymax=Math.max(o.ymin1||1,...series.flatMap(s=>s.pts.map(p=>p.y)));
 const ys=o.y1!=null?null:nice(ymax,5), y0=0, y1=o.y1!=null?o.y1:Math.ceil(ymax/ys)*ys, yst=o.ystep||ys;
 const X=x=>m.l+x/x1*(W-m.l-m.r),Y=y=>m.t+(y1-y)/(y1-y0)*(H-m.t-m.b);
 for(let i=0;i*yst<=y1+1e-9;i++){const v=+(i*yst).toFixed(6);el("line",{x1:m.l,x2:W-m.r,y1:Y(v),y2:Y(v),stroke:css("--grid")},svg);el("text",{x:m.l-6,y:Y(v)+4,"text-anchor":"end"},svg).textContent=v;}
 const xs=nice(x1,Math.max(2,Math.min(10,Math.floor((W-m.l-m.r)/70))));for(let i=0;i*xs<=x1+1e-9;i++){const x=+(i*xs).toFixed(6);el("text",{x:X(x),y:H-8,"text-anchor":"middle"},svg).textContent=x+" min";}
 if(o.now!=null)el("line",{x1:X(o.now),x2:X(o.now),y1:m.t,y2:H-m.b,stroke:css("--grid"),"stroke-width":2},svg);
 series.forEach(s=>{if(!s.pts.length)return;
  if(s.line!==false){let d="";s.pts.forEach((p,i)=>{d+=(i?`H${X(p.x)}V${Y(p.y)}`:`M${X(p.x)},${Y(p.y)}`);});
   if(o.now!=null)d+=`H${X(Math.max(o.now,s.pts[s.pts.length-1].x))}`;el("path",{d,fill:"none",stroke:s.c,"stroke-width":2.2,"stroke-dasharray":s.dash||""},svg);}
  s.pts.forEach(p=>{el("circle",{cx:X(p.x),cy:Y(p.y),r:s.r||3.5,fill:s.c,stroke:css("--surface"),"stroke-width":1.5},svg);
   const h=el("circle",{cx:X(p.x),cy:Y(p.y),r:10,fill:"transparent"},svg);
   h.addEventListener("mousemove",ev=>{tip.innerHTML=p.tip;tip.style.display="block";tip.style.left=ev.clientX+12+"px";tip.style.top=ev.clientY+10+"px";});
   h.addEventListener("mouseleave",()=>tip.style.display="none");});
  if(!o.noLabel){const last=s.pts[s.pts.length-1];el("text",{x:X(Math.max(o.now||0,last.x))+6,y:Y(last.y)+4,style:"font-weight:600;fill:"+css("--text")},svg).textContent=last.y+(o.unit||"");}});}
// single-hue sequential scale: light (0) to mid-dark blue (all); text stays in normal text colour
const LO=[34,42,56],HI=[38,118,214];
const shade=f=>`rgb(${LO.map((v,i)=>Math.round(v+(HI[i]-v)*f)).join(",")})`;
document.getElementById("scalebar").style.background=`linear-gradient(90deg,${shade(0)},${shade(1)})`;
const pct=(a,b)=>b?+(100*a/b).toFixed(1):0;
let D=null;
function draw(){const d=D;if(!d)return;
 const t0=d.start||(d.evals[0]&&d.evals[0].t)||d.now, now=(d.now-t0)/60, mins=e=>+((e.t-t0)/60).toFixed(2);
 const F=[],Hd=[],C=[],M=[],S=[],K=[],Q={};
 d.evals.forEach(e=>{const a=e.acceptance,m=e.metrics,x=mins(e),lab=`${esc(e.event)} at ${x.toFixed(1)} min`,sets=a&&a.sets||{};
  const f=sets.feedback,h=sets.holdout;
  if(f&&f.checks!=null)F.push({x,y:pct(f.checks_passed,f.checks),tip:`${lab}<br>feedback ${f.checks_passed}/${f.checks} checks (${pct(f.checks_passed,f.checks)}%)<br>groups ${f.groups_passed}/${Object.keys(f.groups||{}).length}, cells ${f.cells_passed}/${Object.keys(f.cells||{}).length}`});
  if(h&&h.checks!=null)Hd.push({x,y:pct(h.checks_passed,h.checks),tip:`${lab}<br>held-out ${h.checks_passed}/${h.checks} checks (${pct(h.checks_passed,h.checks)}%)<br>groups ${h.groups_passed}/${Object.keys(h.groups||{}).length}, cells ${h.cells_passed}/${Object.keys(h.cells||{}).length}`});
  if(m&&m.coverage!=null)C.push({x,y:m.coverage,tip:`${lab}<br>coverage ${m.coverage}% (${m.instructions_missed} of ${m.instructions} instructions missed)`});
  if(m&&m.mutation!=null)M.push({x,y:m.mutation,tip:`${lab}<br>mutation ${m.mutation}% (${m.mutants_survived} of ${m.mutants} survived)`});
  const q=e.code_quality;
  const size=e.main_statements!=null?e.main_statements:(q&&q.size!=null?q.size:null);
  if(size!=null)S.push({x,y:size,tip:`${lab}<br>${size} statements`});
  if(q&&q.class_count!=null)K.push({x,y:q.class_count,tip:`${lab}<br>${q.class_count} classes`});
  if(q){const tq=lab+"<br>"+Object.keys(CQ).filter(k=>q[k]!=null).map(k=>`${k} ${q[k]}`).join(", ");
   for(const k in CQ)if(typeof q[k]==="number")(Q[k]=Q[k]||[]).push({x,y:q[k],tip:tq});}});
 const nowX=d.done?null:now;
 chart(document.getElementById("checks"),[{pts:F,c:css("--s1")},{pts:Hd,c:css("--s2"),dash:"6 4"}],{y1:100,ystep:20,unit:"%",now:nowX});
 chart(document.getElementById("quality"),[{pts:C,c:css("--s3")},{pts:M,c:css("--s4"),dash:"6 4"}],{y1:100,ystep:20,unit:"%",now:nowX});
 const cqKeys=Object.keys(CQ).filter(k=>Q[k]&&Q[k].some(p=>p.y!==0));
 document.getElementById("cqleg").innerHTML=cqKeys.length?cqKeys.map(k=>`<span><span class="sw" style="border-color:${CQ[k][0]};border-top-style:${CQ[k][1]?"dashed":"solid"}"></span>${k}</span>`).join(""):"<span>all keys are 0 so far</span>";
 chart(document.getElementById("cq"),cqKeys.map(k=>({pts:Q[k],c:CQ[k][0],dash:CQ[k][1]})),{now:nowX,noLabel:true,ymin1:5});
 chart(document.getElementById("size"),[{pts:S,c:css("--s1")}],{now:nowX,ymin1:10});
 chart(document.getElementById("classes"),[{pts:K,c:css("--s4")}],{now:nowX,ymin1:5});
 // tiles
 const lastE=k=>{for(let i=d.evals.length-1;i>=0;i--){const v=k(d.evals[i]);if(v!=null)return v;}return null;};
 const la=lastE(e=>e.acceptance||null), lf=lastE(e=>e.acceptance&&e.acceptance.sets&&e.acceptance.sets.feedback||null),
       lh=lastE(e=>e.acceptance&&e.acceptance.sets&&e.acceptance.sets.holdout||null), lm=lastE(e=>e.metrics||null), lq=lastE(e=>e.code_quality||null);
 const setTxt=(id,s)=>{document.getElementById(id).textContent=la&&la.ready===false?"verifier not ready":(la&&la.compile_ok===false?"does not compile":(s?`${s.checks_passed} / ${s.checks}`:"–"));};
 setTxt("tF",lf);setTxt("tH",lh);
 document.getElementById("tCells").textContent=lh&&lh.cells?Object.values(lh.cells).filter(v=>v[1]>0&&v[0]===v[1]).length+" / 24":"–";
 document.getElementById("tC").textContent=lm&&lm.coverage!=null?lm.coverage+"%":"–";
 document.getElementById("tM").textContent=lm&&lm.mutation!=null?lm.mutation+"%":"–";
 document.getElementById("tT").textContent=lm&&lm.own_tests!=null?lm.own_tests+(lm.own_tests_failing&&lm.own_tests_failing.length?` (${lm.own_tests_failing.length} failing)`:""):"–";
 document.getElementById("tS").textContent=S.length?S[S.length-1].y:"–";
 document.getElementById("tK").textContent=lq&&lq.class_count!=null?lq.class_count:"–";
 const endMin=d.done?(d.evals.length?mins(d.evals[d.evals.length-1]):0):now;
 document.getElementById("tMin").textContent=d.start||d.evals.length?endMin.toFixed(1):"–";
 document.getElementById("tRun").textContent=(d.done?"ended":"running")+" · "+d.turns;
 document.getElementById("status").textContent=(d.done?"run ended":"Haiku is working")+` · ${d.evals.length} evaluations logged · updates every 5 s`+(lm&&lm.build_ok===false?" · last build failed":"");
 // matrix: latest held-out, else latest feedback
 let ms=null,mname="";for(let i=d.evals.length-1;i>=0&&!ms;i--){const s=d.evals[i].acceptance&&d.evals[i].acceptance.sets;if(s&&s.holdout){ms=s.holdout;mname=`held-out set, evaluation at ${mins(d.evals[i]).toFixed(1)} min`;}}
 if(!ms)for(let i=d.evals.length-1;i>=0&&!ms;i--){const s=d.evals[i].acceptance&&d.evals[i].acceptance.sets;if(s&&s.feedback){ms=s.feedback;mname=`feedback set (no held-out result yet), evaluation at ${mins(d.evals[i]).toFixed(1)} min`;}}
 document.getElementById("mttl").textContent="Route matrix: source (row) → sink (column) · "+(ms?mname:"no verifier result yet");
 const cells=ms&&ms.cells||{};
 document.getElementById("matrix").innerHTML="<tr><th></th>"+SINKS.map(k=>`<th>${k}</th>`).join("")+"</tr>"+SOURCES.map(src=>`<tr><th class="src">${src}</th>`+SINKS.map(snk=>{const v=cells[src+">"+snk];
   if(!v||!v[1])return `<td class="c nd" title="${src} → ${snk}: no data">–</td>`;
   return `<td class="c" style="background:${shade(v[0]/v[1])}" title="${src} → ${snk}: ${v[0]} of ${v[1]} checks pass">${v[0]}/${v[1]}</td>`;}).join("")+"</tr>").join("");
 const extra=Object.keys(cells).filter(c=>{const [a,b]=c.split(">");return !SOURCES.includes(a)||!SINKS.includes(b);});
 const g=ms&&ms.groups||{};
 document.getElementById("gttl").textContent="Groups · "+(ms?mname:"no verifier result yet");
 document.getElementById("groups").innerHTML="<tr><th>group</th><th>passed / total</th></tr>"+Object.keys(g).sort().map(k=>`<tr><td>${esc(k)}</td><td>${g[k][0]} / ${g[k][1]}</td></tr>`).join("")
   +(extra.length?`<tr><td colspan="2" style="color:var(--text2)">cells outside the grid: ${extra.map(c=>esc(c)+" "+cells[c].join("/")).join(", ")}</td></tr>`:"");
 // last 12 evaluations
 const xy=s=>s&&s.checks!=null?`${s.checks_passed}/${s.checks}`:"–";
 document.getElementById("evals").innerHTML="<tr><th>min</th><th>event</th><th>feedback</th><th>held-out</th><th>coverage</th><th>mutation</th><th>size</th><th>first failing check</th></tr>"+d.evals.slice().reverse().slice(0,12).map(e=>{const a=e.acceptance||{},m=e.metrics,s=a.sets||{},q=e.code_quality;
  const size=e.main_statements!=null?e.main_statements:(q&&q.size!=null?q.size:"–");
  let ff=(s.feedback&&s.feedback.failing&&s.feedback.failing[0])||(s.holdout&&s.holdout.failing&&s.holdout.failing[0])||"";
  if(a.ready===false)ff="(verifier not ready)";else if(a.compile_ok===false)ff="compile error: "+(a.compile_error||"");
  if(e.event==="observe_error"&&e.error)ff=String(e.error);
  return `<tr><td>${mins(e).toFixed(1)}</td><td>${esc(e.event)}</td><td>${xy(s.feedback)}</td><td>${xy(s.holdout)}</td><td>${m&&m.coverage!=null?m.coverage+"%":"–"}</td><td>${m&&m.mutation!=null?m.mutation+"%":"–"}</td><td>${size}</td><td class="mono">${esc(ff.slice(0,140))}</td></tr>`;}).join("");}
async function refresh(){try{D=await(await fetch("data.json",{cache:"no-store"})).json();}catch(e){document.getElementById("status").textContent="data endpoint not reachable; retrying every 5 s";return;}
 try{draw();}catch(e){document.getElementById("status").textContent="draw error: "+e.message;}}
refresh();setInterval(refresh,5000);window.addEventListener("resize",draw);
</script></body></html>"""


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/data.json"):
            body, ctype = json.dumps(data()).encode(), "application/json"
        elif self.path in ("/", "/index.html"):
            body, ctype = PAGE.encode(), "text/html; charset=utf-8"
        else:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8767)
    ap.add_argument("--log", default=PATHS["log"])
    ap.add_argument("--start", default=PATHS["start"])
    ap.add_argument("--stream", default=PATHS["stream"])
    ap.add_argument("--exit-file", default=PATHS["exit"])
    a = ap.parse_args()
    PATHS.update(log=a.log, start=a.start, stream=a.stream, exit=a.exit_file)
    print(f"ss dashboard: http://127.0.0.1:{a.port}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", a.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
