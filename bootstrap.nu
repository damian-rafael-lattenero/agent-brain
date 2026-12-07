#!/Users/lattenero/.local/bin/nu-nightly
# bootstrap.nu: checks and prepares what the Makefile assumes. Idempotent.
# Nothing here needs sudo. JDKs are Amazon Corretto only (house rule).
#
# Migrated from bootstrap.sh on 2026-11-02.

type PathText = string
type MessageText = string
type VersionText = string
type VerdictFlag = bool
type ExitCode = int
type ShellResult = record<exit_code: int, stdout: string, stderr: string>

def ok [msg: MessageText]: nothing -> nothing {
    print $"  ✓ ($msg)"
}

def miss [msg: MessageText]: nothing -> nothing {
    print $"  ✗ ($msg)"
}

export def is-exec [path: PathText]: nothing -> VerdictFlag {
    (do { ^test -x $path } | complete).exit_code == 0
}

# The house JDK rule: Amazon Corretto only, never Homebrew's openjdk nor Temurin.
export def corretto? [versionStderr: VersionText]: nothing -> VerdictFlag {
    $versionStderr | str contains "Corretto"
}

# The run's exit contract: any missing dependency fails the bootstrap.
export def exit-code [missing: VerdictFlag]: nothing -> ExitCode {
    if $missing { 1 } else { 0 }
}

# JDK 25 from a Corretto build: probe, classify, announce; true when it is there.
def ensure-jdk []: nothing -> VerdictFlag {
    let home: ShellResult = (do { ^/usr/libexec/java_home -v 25 } | complete)
    if $home.exit_code != 0 {
        miss "install with: brew install --cask corretto@25"
        return false
    }
    let java_home: PathText = ($home.stdout | str trim)
    let java_bin: PathText = ($java_home | path join "bin/java")
    let version: ShellResult = (do { ^$java_bin -version } | complete)
    if (corretto? $version.stderr) {
        ok $java_home
        return true
    }
    miss "install with: brew install --cask corretto@25"
    false
}

# Ollama reachable and the default embedding model present (pulled if missing).
def ensure-embed-model []: nothing -> VerdictFlag {
    if (which ollama | is-empty) {
        miss "install with: brew install ollama"
        return false
    }
    let tags: VerdictFlag = (try { http get -m 2sec http://127.0.0.1:11434/api/tags | ignore; true } catch { false })
    if not $tags {
        miss "server not running: run 'ollama serve' \(or: brew services start ollama\)"
        return false
    }
    let listed: ShellResult = (do { ^ollama list } | complete)
    if ($listed.stdout | str contains "nomic-embed-text") {
        ok "model present"
        return true
    }
    print "  … pulling nomic-embed-text"
    let pull: ShellResult = (do { ^ollama pull nomic-embed-text } | complete)
    if $pull.exit_code == 0 {
        ok "model pulled"
        return true
    }
    miss "ollama pull nomic-embed-text failed"
    false
}

def main []: nothing -> nothing {
    let repo: PathText = $env.FILE_PWD
    cd $repo
    mut missing: VerdictFlag = false

    print "▶ JDK 25 \(Amazon Corretto\)"
    if not (ensure-jdk) { $missing = true }

    print "▶ Docker runtime \(colima\)"
    let docker: ShellResult = (do { ^docker info } | complete)
    if $docker.exit_code == 0 {
        ok "docker reachable"
    } else {
        miss "start it with: colima start   \(install: brew install colima docker docker-compose\)"
        $missing = true
    }

    print "▶ Ollama + nomic-embed-text \(default embedding provider, 768 dims\)"
    if not (ensure-embed-model) { $missing = true }

    print "▶ Gradle wrapper + dependencies"
    # gated (the silent-continue law: nu does not raise on exit codes — a
    # failed installDist must not end in a "ready" line)
    let build: ShellResult = (do { ^./gradlew --quiet :core:installDist } | complete)
    if $build.exit_code != 0 {
        print -e ($build.stderr | str trim)
        miss "installDist failed — fix the build first"
        exit 1
    }
    ok "core/build/install/agent-brain/bin/agent-brain"

    let code: ExitCode = (exit-code $missing)
    if $code != 0 {
        print "bootstrap: something is missing \(see ✗ above\)"
        exit $code
    }
    print "✓ ready: make up && make test && make bb"
}
