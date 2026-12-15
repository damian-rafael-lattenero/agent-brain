# health-check.nu unit — the layer verdicts, pinned with literal fixtures:
# the launchd labels that are missing, the agent-brain containers that are not
# healthy (and only its own family), the chat classifier (DOWN / SLOW / count),
# and the index-freshness law with the clock injected.
# kind: unit
use std/assert
use ../health-check.nu [missing-labels unhealthy-containers chat-ok chat-detail index-verdict worker-verdict memory-pipeline-verdict]

type Count = int
type Clock = datetime
type DateText = string
type VerdictFlag = bool
type DetailText = string
type AgentRow = record<pid: string, exit: string, label: string>
type AgentRows = table<pid: string, exit: string, label: string>
type ContainerRow = record<name: string, status: string>
type ContainerRows = table<name: string, status: string>
type WorkerRow = record<name: string, restarts: int, heartbeatAgeMs: int>
type WorkerRows = list<WorkerRow>
type ChatProbe = record<answer: string, ok: bool>
type CheckVerdict = record<ok: bool, detail: string, hint: string>
type NeedLabels = list<string>
type MissingLabels = list<string>

let agents: AgentRows = [[pid exit label]; ["501" "0" "com.zcode.colima"] ["502" "0" "com.zcode.agent-brain"] ["503" "78" "com.zcode.brain-mcp"] ["504" "0" "com.other.something"]]
let need: NeedLabels = ["com.zcode.colima" "com.zcode.stack-up" "com.zcode.agent-brain" "com.zcode.brain-mcp"]
let missing: MissingLabels = (missing-labels $agents $need)
assert equal $missing ["com.zcode.stack-up"] "only the unloaded label is missing, matched exactly"
assert equal (missing-labels $agents $need | length) 1
let allLoaded: MissingLabels = (missing-labels ($agents | append [{pid: "505", exit: "0", label: "com.zcode.stack-up"}]) $need)
assert equal $allLoaded [] "all four loaded is no gap"

let containers: ContainerRows = [[name status]; ["agent-brain-pg" "Up (healthy)"] ["agent-brain-redpanda" "Up (unhealthy)"] ["agent-brain-prometheus" "Up (healthy)"] ["pg-base" "Up (unhealthy)"] ["something" "Exited"]]
let bad: ContainerRows = (unhealthy-containers $containers)
assert equal ($bad | get name) ["agent-brain-redpanda"] "only the brain family's unhealthy container is bad"

let answered: ChatProbe = {answer: "ok", ok: true}
assert (chat-ok $answered 0.8sec) "a sub-second answer is healthy"
assert (not (chat-ok $answered 15sec)) "the budget itself is not healthy"
assert (not (chat-ok {answer: "connection refused", ok: false} 0.2sec)) "a failed probe is not healthy"

assert equal (chat-detail $answered 0.8sec 3) "3 models, chat 800ms"
let slow: DetailText = (chat-detail $answered 30sec 3)
assert equal $slow "chat SLOW: 30sec — degraded runner or queue (15/11: qwen starvation)"
let dead: DetailText = (chat-detail {answer: "connection refused", ok: false} 0.2sec 3)
assert equal $dead "chat DOWN: connection refused"

let now: Clock = ("2026-12-06T12:00:00" | into datetime)
let fresh: CheckVerdict = (index-verdict "2026-12-04" $now)
assert $fresh.ok "two days old is fresh"
assert equal $fresh.detail "last index run 2026-12-04"
let stale: CheckVerdict = (index-verdict "2026-11-20" $now)
assert (not $stale.ok) "sixteen days old is stale"
let absent: DateText = ""
let none: CheckVerdict = (index-verdict $absent $now)
assert (not $none.ok) "no recorded run is a failed layer"
assert equal $none.detail "no index run recorded"

let freshWorkers: WorkerRows = [{name: "bus-tailer", restarts: 0, heartbeatAgeMs: 900} {name: "memory-worker", restarts: 2, heartbeatAgeMs: 250}]
let freshWorker: CheckVerdict = (worker-verdict $freshWorkers)
assert $freshWorker.ok "a beating memory worker is healthy"
assert equal $freshWorker.detail "memory worker beat 250 ms"
let staleWorkers: WorkerRows = [{name: "memory-worker", restarts: 8, heartbeatAgeMs: 600000}]
let staleWorker: CheckVerdict = (worker-verdict $staleWorkers)
assert (not $staleWorker.ok) "a stale memory worker fails the brain layer"
assert equal $staleWorker.detail "memory worker stale 600000 ms — learning stopped"
let absentWorker: CheckVerdict = (worker-verdict [])
assert $absentWorker.ok "a brain without the worker field is tolerated during rollout"
assert equal $absentWorker.detail "no worker liveness reported (pre-liveness brain)"

let calm: CheckVerdict = (memory-pipeline-verdict 9 "Closed")
assert $calm.ok "a small backlog and a closed breaker is healthy"
assert equal $calm.detail "backlog 9 turns, breaker Closed"
let stuck: CheckVerdict = (memory-pipeline-verdict 51 "Closed")
assert (not $stuck.ok) "a backlog past the limit fails"
assert equal $stuck.detail "backlog 51 turns — worker stuck or provider slow"
let openBreaker: CheckVerdict = (memory-pipeline-verdict 0 "Open")
assert (not $openBreaker.ok) "an open embed breaker fails"
assert equal $openBreaker.detail "embed breaker OPEN — backlog 0 turns"

print "health-check ok — missing labels, unhealthy family, chat classifier, index run freshness, worker liveness, memory pipeline"
exit 0
