#!/opt/homebrew/bin/nu
# probe-opencode-models.nu — scratch, read-only. Asks OpenCode Go, for the
# bot's key: which candidate last rung answers (kimi-k3, deepseek-v4-pro,
# glm-5.4), and whether glm-5.3-flash / kimi-k3 accept an image (the vision
# leg without z.ai). One tiny request each; a 4xx costs no tokens.

# aliases: strict

export type ModelId = string
export type BaseUrl = string
export type ConfigPath = path
export type BodyText = string
export type Chars = int
export type Headers = record<Authorization: string, 'User-Agent': string, 'x-opencode-session': string>
export type Config = record<opencodeApiKey: string>
export type Effort = string
export type UserAgent = string
export type SessionId = string
export type Question = string
export type DataUrl = string
export type Stream = bool
export type HasImage = bool
export type Probe = record<model: ModelId, effort: Effort, stream: Stream, image: HasImage>
export type Probes = list<Probe>
export type Tag = string

# boundary: OpenCode's own JSON answer, printed as text at once; and the request body built as a record
export type RawWire = any

const CONFIG: ConfigPath = '/Users/lattenero/.zcode/whatsdigest-kt/config.json'
const BASE: BaseUrl = 'https://opencode.ai/zen/go/v1'
const NO_EFFORT: Effort = ''
const LOW_EFFORT: Effort = 'low'
const USER_AGENT: UserAgent = 'whatsdigest-bot/0.1'
const SESSION: SessionId = '00000000-0000-4000-8000-000000000001'
const SLICE: Chars = 260
const QUESTION: Question = 'Reply with one word: what color is this image?'
# a 1x1 red PNG
const RED_PIXEL: DataUrl = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg=='

# the text ping: the effort knob rides only when the probe names one
# purity: strict
def ping-body-plain [probe: Probe]: nothing -> BodyText {
    let base: RawWire = {model: $probe.model, max_tokens: 1, stream: $probe.stream, messages: [{role: 'user', content: 'ping'}]}
    let body: RawWire = (if ($probe.effort | is-empty) { $base } else { $base | merge {reasoning_effort: $probe.effort} })
    $body | to json --raw
}

# one tiny image question, with the effort knob the probe names
# purity: strict
def image-body [probe: Probe]: nothing -> BodyText {
    let body: RawWire = {model: $probe.model, max_tokens: 20, stream: $probe.stream, reasoning_effort: $probe.effort, messages: [{role: 'user', content: [{type: 'text', text: $QUESTION}, {type: 'image_url', image_url: {url: $RED_PIXEL}}]}]}
    $body | to json --raw
}

# the request body: the image question or the text ping
# purity: strict
def ping-body [probe: Probe]: nothing -> BodyText {
    if $probe.image { image-body $probe } else { ping-body-plain $probe }
}

# one tiny request; the provider's answer or its full error text
# effect: network
def outcome [headers: Headers, probe: Probe]: nothing -> Tag {
    let url: BaseUrl = $"($BASE)/chat/completions"
    let tag: Tag = $"($probe.model) [($probe.effort)] image=($probe.image)"
    try {
        let done: RawWire = (http post --headers $headers --content-type application/json $url (ping-body $probe))
        $"($tag): 200 ($done | to json --raw | str substring 0..$SLICE)"
    } catch {|err|
        $"($tag): ($err.msg | str substring 0..$SLICE)"
    }
}

def main []: nothing -> nothing {
    let cfg: Config = (open $CONFIG)
    let headers: Headers = {
        Authorization: $"Bearer ($cfg.opencodeApiKey)",
        'User-Agent': $USER_AGENT,
        'x-opencode-session': $SESSION,
    }
    let probes: Probes = [
        {model: 'kimi-k3', effort: $NO_EFFORT, stream: false, image: false}
        {model: 'kimi-k3', effort: $LOW_EFFORT, stream: false, image: false}
        {model: 'deepseek-v4-pro', effort: $LOW_EFFORT, stream: false, image: false}
        {model: 'glm-5.4', effort: $LOW_EFFORT, stream: false, image: false}
        {model: 'glm-5.3-flash', effort: $LOW_EFFORT, stream: false, image: true}
        {model: 'kimi-k3', effort: $NO_EFFORT, stream: false, image: true}
    ]
    $probes | each {|p| outcome $headers $p } | print
}
