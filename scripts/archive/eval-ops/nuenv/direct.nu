export-env {
    $env.PATH = ($env.PATH | append "/opt/homebrew/bin")
}

type Text = string

def main []: nothing -> nothing {
    let p: Text = ($env.PATH | str join ":")
    print $p
}
