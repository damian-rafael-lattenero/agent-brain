#!/usr/bin/env nu

const URL: string = "http://127.0.0.1:8767/mcp"
const TOKEN_FILE: string = "/Users/lattenero/.zcode/agent-brain/mcp.token"
const PROTOCOL: string = "2025-06-18"

def parse-envelope [body: any]: nothing -> record {
    let message: record = if (($body | describe) | str starts-with "record") {
        $body
    } else {
        try {
            $body | from json
        } catch {
            let eventLine: string = ($body | lines | where {|line| $line | str starts-with "data:" } | last)
            $eventLine | str replace "data:" "" | str trim | from json
        }
    }
    let result: record = ($message.result? | default {})
    let content: list = ($result.content? | default [])
    if ($content | is-empty) {
        error make {msg: $"the MCP answer had no content: ($body)"}
    }
    ($content | first | get text) | from json
}

def main [query: string]: nothing -> nothing {
    let token: string = (open --raw $TOKEN_FILE | str trim)
    let baseHeaders: record = {
        Authorization: $"Bearer ($token)"
        Accept: "application/json, text/event-stream"
    }
    let init: record = (http post --full -t application/json -H $baseHeaders $URL {
        jsonrpc: "2.0"
        id: 1
        method: "initialize"
        params: {
            protocolVersion: $PROTOCOL
            capabilities: {}
            clientInfo: {name: "nu-rag-answer-verify", version: "1"}
        }
    })
    let responseHeaders: list<record> = ($init.headers.response? | default [])
    let rawSessions: list<any> = (
        $responseHeaders
            | where {|header| ($header.name | str lowercase) == "mcp-session-id" }
            | get value
    )
    let rawSession: any = if ($rawSessions | is-empty) { null } else { $rawSessions | first }
    let session: string = (match ($rawSession | describe) {
        "nothing" => ""
        "list<string>" => ($rawSession | first)
        _ => ($rawSession | into string)
    })
    if ($session | is-empty) {
        error make {msg: "initialize returned no session id"}
    }
    let headers: record = {
        Authorization: $"Bearer ($token)"
        Accept: "application/json, text/event-stream"
        "Mcp-Session-Id": $session
    }
    http post --full -t application/json -H $headers $URL {
        jsonrpc: "2.0"
        method: "notifications/initialized"
    } | ignore
    let call: record = (http post --full -t application/json -H $headers $URL {
        jsonrpc: "2.0"
        id: 2
        method: "tools/call"
        params: {name: "rag_answer", arguments: {query: $query, k: 5}}
    })
    let envelope: record = (parse-envelope $call.body)
    let outcome: record = ($envelope.result.outcome)
    print ({status: $envelope.status, toolVersion: $envelope.meta.tool_version, outcome: $outcome.type} | to json)
    print ($outcome | to json)
}
