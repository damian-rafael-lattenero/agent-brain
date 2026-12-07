# The launchd entry point reads the durable embedding key once; a missing file
# produces no key, so main preserves an explicitly configured environment.
# kind: unit
# kind: e2e
use std/assert
use /Users/lattenero/Projects/agent-brain/scripts/rag-nightly.nu [read-embedding-key]

assert equal (read-embedding-key "/Users/lattenero/Projects/agent-brain/scripts/tests/fake-api-key.txt") "test-opencode-key"
assert equal (read-embedding-key "/Users/lattenero/Projects/agent-brain/scripts/tests/absent-api-key.txt") ""

print "rag-nightly key relay ok — durable key read once, missing file is empty"
