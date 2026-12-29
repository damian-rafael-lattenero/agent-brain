export-env {
    $env.PATH = ($env.PATH | append "/opt/homebrew/bin")
}

type Text = string

export def show []: nothing -> Text {
    $env.PATH | str join ":"
}
