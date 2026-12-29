#!/usr/bin/env nu

const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

def main [query: string, k: int = 5]: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    let args: list<string> = ["query", $query, "--k", ($k | into string)]
    with-env {OPENCODE_API_KEY: $key, GLM_API_KEY: $key} {
        run-external $BIN ...$args
    }
}
