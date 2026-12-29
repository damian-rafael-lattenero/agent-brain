#!/usr/bin/env nu

const INSTALLED: path = "/Users/lattenero/.zcode/cli/plugins/installed_plugins.json"
const MARKETPLACES: path = "/Users/lattenero/.zcode/cli/plugins/known_marketplaces.json"
const CACHE: path = "/Users/lattenero/.zcode/cli/plugins/cache/dev-agent-brain/brain-mcp"
const MARKETPLACE: path = "/Users/lattenero/.zcode/cli/plugins/marketplaces/dev-agent-brain"
const BACKUP: path = "/Users/lattenero/.zcode/cli/plugins/backups/brain-mcp-0.3.0-marketplace-20261204"

type InstalledRow = record<id: string, version: string, installPath: string, updatedAt: string>
type MarketplaceRow = record<id: string, lastUpdated: string>
type ManifestRow = record<name: string, version: string>
type Verification = record<installedVersion: string, installedPath: string, installedUpdatedAt: string, marketplaceUpdatedAt: string, cachedManifestVersion: string, marketplaceManifestVersion: string, oldCacheKept: bool, marketplaceBackupKept: bool, registryConsistent: bool>

def main []: nothing -> nothing {
    print "[1/5] reading installed registry"
    let installedRows: list<InstalledRow> = (
        open --raw $INSTALLED
            | from json
            | get plugins
            | where id == "brain-mcp@dev-agent-brain"
            | select id version installPath updatedAt
    )
    if ($installedRows | length) != 1 {
        error make {msg: $"expected one installed brain-mcp record, got ($installedRows | length)"}
    }
    let installed: InstalledRow = ($installedRows | first)

    print "[2/5] reading marketplace registry"
    let marketplaceRows: list<MarketplaceRow> = (
        open --raw $MARKETPLACES
            | from json
            | get marketplaces
            | where id == "dev-agent-brain"
            | select id lastUpdated
    )
    if ($marketplaceRows | length) != 1 {
        error make {msg: $"expected one dev-agent-brain marketplace, got ($marketplaceRows | length)"}
    }
    let marketplace: MarketplaceRow = ($marketplaceRows | first)

    print "[3/5] reading cached and marketplace manifests"
    let cachedManifest: ManifestRow = (
        open --raw ($CACHE | path join "0.4.0/.zcode-plugin/plugin.json")
            | from json
            | select name version
    )
    let marketplaceManifest: ManifestRow = (
        open --raw ($MARKETPLACE | path join "brain-mcp/.zcode-plugin/plugin.json")
            | from json
            | select name version
    )

    print "[4/5] checking rollback artifacts"
    let oldCacheKept: bool = (($CACHE | path join "0.3.0") | path exists)
    let marketplaceBackupKept: bool = ($BACKUP | path exists)

    print "[5/5] checking consistency"
    let expectedPath: string = ($CACHE | path join "0.4.0" | into string)
    let checks: list<bool> = [
        ($installed.version == "0.4.0")
        ($installed.installPath == $expectedPath)
        ($cachedManifest.version == "0.4.0")
        ($cachedManifest.name == "brain-mcp")
        ($marketplaceManifest.version == "0.4.0")
        ($marketplaceManifest.name == "brain-mcp")
        $oldCacheKept
        $marketplaceBackupKept
    ]
    let registryConsistent: bool = ($checks | all {|ok| $ok })
    let result: Verification = {
        installedVersion: $installed.version
        installedPath: $installed.installPath
        installedUpdatedAt: $installed.updatedAt
        marketplaceUpdatedAt: $marketplace.lastUpdated
        cachedManifestVersion: $cachedManifest.version
        marketplaceManifestVersion: $marketplaceManifest.version
        oldCacheKept: $oldCacheKept
        marketplaceBackupKept: $marketplaceBackupKept
        registryConsistent: $registryConsistent
    }
    print ($result | to json)
    if not $registryConsistent {
        error make {msg: "the hard plugin upgrade is inconsistent"}
    }
}
