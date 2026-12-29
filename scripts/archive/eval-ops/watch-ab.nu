#!/Users/lattenero/.local/bin/nu-nightly
# Self-terminating watcher for the A/B pipeline receipt. `watch` supplies the
# file event; `exit` is what lets the background task FINISH, which is the only
# thing ZCode's wake-up notification can fire on. Deadline included.
const WS: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const RECEIPT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/rag-ab-pipeline.json"

def main [receipt: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/rag-ab-pipeline.json"]: nothing -> nothing {
    if ($receipt | path exists) {
        print "ALREADY DONE"
        exit 0
    }
    let deadline: datetime = ((date now) + 90min)
    watch $WS | each {|event|
        if ($receipt | path exists) {
            print "RECEIPT LANDED"
            exit 0
        }
        if ((date now) > $deadline) {
            print "DEADLINE"
            exit 1
        }
    }
}
