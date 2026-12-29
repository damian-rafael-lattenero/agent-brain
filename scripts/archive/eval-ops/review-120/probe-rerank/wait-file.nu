#!/usr/bin/env nu
# Wait until a file exists, reactively: a filesystem watch on the parent
# directory wakes the main thread through a job mailbox, and the deadline is
# the failure signal. No polling loop, no sleep.
# aliases: strict

type FilePath = path
type Ok = bool
type JobId = int
type Deadline = duration
type Name = string
type WatchEvent = record<operation: string, path: oneof<string, nothing>, new_path: oneof<string, nothing>>

def ready [path: FilePath]: nothing -> Ok {
    $path | path exists
}

def created-event [event: WatchEvent, target: FilePath]: nothing -> Ok {
    (($event.path? | default '') == $target) or (($event.new_path? | default '') == $target)
}

def watch-until-created [target: FilePath, deadline: Deadline]: nothing -> Ok {
    if (ready $target) { return true }
    let dir: FilePath = ($target | path dirname)
    let name: Name = ($target | path basename)
    let waiter: JobId = (job spawn {
        watch $dir --glob $name --recursive false --quiet
            | where {|event| (created-event $event $target)}
            | first
            | ignore
        'created' | job send 0
    })
    # The file may have landed between the first check and the subscription.
    if (ready $target) {
        try { job kill $waiter } catch { }
        return true
    }
    let ok: Ok = (try { job recv --timeout $deadline; true } catch { false })
    try { job kill $waiter } catch { }
    $ok
}

def main [--path: FilePath, --deadline: Deadline = 15min]: nothing -> nothing {
    let ok: Ok = (watch-until-created $path $deadline)
    if not $ok {
        error make {msg: $"timeout waiting for ($path)"}
    }
    print $"ready: ($path)"
}
