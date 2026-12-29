#!/opt/homebrew/bin/nu
# Probe the selected OpenCode Go models without printing credentials.
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const BASE: string = "https://opencode.ai/inference/go/openai/v1"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>

def call-api [key: string, path: string, body: record]: nothing -> CompletedProcess {
    do {
        ^curl -s -m 120 -H $"Authorization: Bearer ($key)" -H "Content-Type: application/json" -H "x-opencode-session: brain-model-probe" -d ($body | to json) $"($BASE)/($path)"
    } | complete
}

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    let embedding: CompletedProcess = (call-api $key "embeddings" {
        model: "qwen3-embedding-8b"
        input: ["the migration runner takes advisory lock 727001"]
        dimensions: 4096
    })
    let chat: CompletedProcess = (call-api $key "chat/completions" {
        model: "deepseek-v4.1-flash"
        temperature: 0
        response_format: {type: "json_object"}
        messages: [
            {role: "system", content: "Reply only with JSON {\"ok\":true}."}
            {role: "user", content: "Return the JSON object now."}
        ]
        max_tokens: 32
    })
    let embeddingJson: record = ($embedding.stdout | from json)
    let chatJson: record = ($chat.stdout | from json)
    {
        embeddingExit: $embedding.exit_code
        embeddingDimensions: ($embeddingJson.data | first | get embedding | length)
        embeddingError: ($embeddingJson.error? | default null)
        chatExit: $chat.exit_code
        chatResponse: ($chatJson.choices? | default [] | first | get message.content)
        chatError: ($chatJson.error? | default null)
    } | to json | print
}
