#!/usr/bin/env nu
# Wait for a Fleet tab's run.status with a bounded absence-event poll. The
# status file appears only when the foreign process exits; the deadline bounds
# the wait.
# aliases: strict

type FilePath = path
type Minutes = int
type Seconds = int
type Deadline = datetime
type Flag = bool
type StatusText = string

def finished [status: FilePath]: nothing -> Flag {
    if not ($status | path exists) {
        return false
    }
    let text: StatusText = (open --raw $status | str trim)
    ($text | is-not-empty)
}

def poll [status: FilePath, deadline: Deadline]: nothing -> Flag {
    if (finished $status) {
        return true
    }
    if (date now) >= $deadline {
        return false
    }
    sleep 5sec
    poll $status $deadline
}

def main [--status: FilePath, --minutes: Minutes = 45]: nothing -> nothing {
    let deadline: Deadline = ((date now) + ($minutes * 1min))
    let done: Flag = (poll $status $deadline)
    if $done {
        print $"tab finished · status ($status)"
    } else {
        error make {msg: $"tab did not finish within ($minutes) minutes"}
    }
}
