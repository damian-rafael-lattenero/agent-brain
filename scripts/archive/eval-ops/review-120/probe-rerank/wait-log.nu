#!/usr/bin/env nu
# Wait until a log file contains a marker, reactively: a filesystem watch on
# the file's parent filters write events by re-reading the log inside the
# predicate, and the job mailbox's deadline is the failure signal. No polling
# loop, no sleep.
# aliases: strict

type FilePath = path
type Text = string
type Ok = bool
type JobId = int
type Deadline = duration
type Name = string
type WatchEvent = record<operation: string, path: oneof<string, nothing>, new_path: oneof<string, nothing>>

def contains [path: FilePath, marker: Text]: nothing -> Ok {
    try { (open --raw $path) | str contains $marker } catch { false }
}

def event-touches [event: WatchEvent, target: FilePath]: nothing -> Ok {
    (($event.path? | default '') == $target) or (($event.new_path? | default '') == $target)
}

def wait-until [path: FilePath, marker: Text, deadline: Deadline]: nothing -> Ok {
    if (contains $path $marker) { return true }
    let dir: FilePath = ($path | path dirname)
    let name: Name = ($path | path basename)
    let waiter: JobId = (job spawn {
        watch $dir --glob $name --recursive false --quiet
            | where {|event| (event-touches $event $path) and (contains $path $marker)}
            | first
            | ignore
        'found' | job send 0
    })
    let ok: Ok = (try { job recv --timeout $deadline; true } catch { false })
    try { job kill $waiter } catch { }
    $ok
}

def main [--path: FilePath, --marker: Text, --deadline: Deadline = 30min]: nothing -> nothing {
    let ok: Ok = (wait-until $path $marker $deadline)
    if not $ok {
        error make {msg: $"timeout waiting for ($marker) in ($path)"}
    }
    print $"ready: ($marker) in ($path)"
}
