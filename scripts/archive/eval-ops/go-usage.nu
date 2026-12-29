#!/Users/lattenero/.local/bin/nu-nightly
# Read-only: how much of the Go allowance is left. The key is read from the
# local file and never printed.
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    ^curl -s -H $"Authorization: Bearer ($key)" https://opencode.ai/inference/go/v1/usage
    print ""
}
