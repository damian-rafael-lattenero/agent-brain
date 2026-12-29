#!/Users/lattenero/.local/bin/nu-nightly
# When the A/B pipeline writes its receipt, send both arms' medians to the
# firehose bot once and boot out. The chat wake-up is not required for the
# result to reach the owner. Read-only against the receipts; one outbound
# message, the same sender the reindex progress used.
use /Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/questions-progress.nu send-fire
const WS: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const RECEIPT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/rag-ab-pipeline.json"
const STATE: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/ab-notified.json"
const LABEL: string = "com.zcode.brain-rag-ab-notify"

def arm-summary [name: string, path: string]: nothing -> string {
    if not ($path | path exists) { return $"($name): no receipt" }
    let r: record = (open --raw $path | from json)
    let s: record = ($r.summary? | default {})
    $"($name): target ($s.medianTarget? | default "?")/40 · answer ($s.medianAnswer5? | default "?") · evidence ($s.medianEvidence5? | default "?") · p95max ($s.maximumP95Ms? | default ($s.maxP95Ms? | default "?"))ms"
}

def main []: nothing -> nothing {
    if ($STATE | path exists) { return }
    if not ($RECEIPT | path exists) { return }
    let baseline: string = (arm-summary "baseline" $"($WS)/production-eval3.json")
    let relaxed: string = (arm-summary "relaxed" $"($WS)/ab-relaxed.json")
    send-fire $"📊 RAG A/B finished\n($baseline)\n($relaxed)" true
    {notifiedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z")} | to json | save --force $STATE
    ^launchctl bootout gui/501 $LABEL
}
