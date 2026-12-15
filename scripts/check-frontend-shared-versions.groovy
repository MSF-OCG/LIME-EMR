#!/usr/bin/env groovy
/*
  Fails the build when the built app shell shares a library at a version other than the
  one distro/frontend/openmrs-cli/package.json records in "appShellShares".
  Run from distro/pom.xml at compile, after Ozone's frontend build (process-resources)
  has written the frontend.

  The app shell hands React, Carbon, i18next and the rest to every ESM as module
  federation singletons, and its openmrs.<hash>.js lists them in
  scopeToSharingDataMapping as {name:"<package>",version:"<version>",...}. Built from an
  unpinned npx install on 2026-11-11, UVL's shell shared @carbon/react 1.120.0 instead
  of 1.119.0, and production lost its Carbon styling (location picker, patient-chart
  left nav) without a single error.

  From openmrs 11.0.1-pre.6326 the CLI no longer builds the shell: it copies the one
  prebuilt in @openmrs/esm-app-shell, so the shared versions come with the openmrs pin
  and npm overrides cannot change them. "appShellShares" records what that shell
  shares, checked on UAT. When you move the openmrs pin, read the new versions from
  node_modules/@openmrs/esm-app-shell/dist/openmrs.<hash>.js, check the frontend on
  UAT, then update "appShellShares".
*/
import groovy.json.JsonSlurper

def basedir = project.basedir
def cli = new JsonSlurper().parse(new File(basedir, "frontend/openmrs-cli/package.json"))
def expected = cli.appShellShares
if (!expected) {
    fail("distro/frontend/openmrs-cli/package.json has no \"appShellShares\"; nothing records the libraries the app shell shares.")
}
def coreVersion = cli.dependencies.openmrs

def frontendDir = new File(project.build.directory,
        "${project.artifactId}-${project.version}/distro/binaries/openmrs/frontend")
def shells = (frontendDir.listFiles() ?: []).findAll {
    it.name ==~ /openmrs\.[0-9a-f]+\.js/ && it.text.contains("scopeToSharingDataMapping")
}
if (shells.size() != 1) {
    fail("Expected one app shell (openmrs.<hash>.js with scopeToSharingDataMapping) in ${frontendDir}, found ${shells*.name}.")
}
def shell = shells[0]

def shared = [:]
(shell.text =~ /\{name:"([^"]+)",version:"([^"]+)"/).each { m -> shared.get(m[1], [] as Set) << m[2] }

// react-dom/client, swr/infinite and the like are entry points of the package before the first
// slash after the scope, and are shared at that package's version.
def packageOf = { String name ->
    def parts = name.split("/")
    name.startsWith("@") ? parts.take(2).join("/") : parts[0]
}
// Shared by the shell but not third-party libraries: the framework, which comes with the
// openmrs pin, and module federation's runtime plugin.
def framework = "@openmrs/esm-framework/src/internal"
def notLibraries = [framework, "inject-external-runtime-core-plugin"]

def problems = []
expected.each { name, version ->
    if (!shared[name]) {
        problems << "${name}: listed at ${version} but not shared by the app shell"
    }
}
shared.findAll { name, versions -> !(name in notLibraries) }.each { name, versions ->
    def version = expected[packageOf(name)]
    if (!version) {
        problems << "${name}: shared as ${versions.join(', ')} but not listed in appShellShares"
    } else if (versions != [version] as Set) {
        problems << "${name}: shared as ${versions.join(', ')}, listed as ${version}"
    }
}
if (shared[framework] && shared[framework] != [coreVersion] as Set) {
    problems << "${framework}: shared as ${shared[framework].join(', ')}, but the openmrs CLI is pinned to ${coreVersion}"
}
if (problems) {
    fail("The app shell ${shell.name} does not share the versions in appShellShares:\n  " + problems.join("\n  ") +
            "\nIf the openmrs pin moved on purpose, check the frontend on UAT and update \"appShellShares\" in" +
            " distro/frontend/openmrs-cli/package.json; see 'Pin the OpenMRS frontend build' in distro/pom.xml.")
}
log.info("Verified: ${shell.name} shares " + expected.collect { name, version -> "${name} ${version}" }.join(", "))

/*
  The app shell's CSS-module class names are base64 hashes (F+JnE5oCZsS0FV+Mxzn6Mg==).
  postcss-selector-parser 7.2.0 (2026-11-08) escapes them once more than css-loader 5
  expects, so the built selectors read .F\\\+JnE5... and match nothing: Matsapha UAT
  lost the left nav and other framework styling. Escaped class names never need a
  doubled backslash, so any in the shell's CSS means the selectors are broken.
*/
def doubleEscaped = (frontendDir.listFiles() ?: []).findAll {
    it.name.endsWith(".css") && it.text.contains("\\\\")
}
if (doubleEscaped) {
    fail("The app shell CSS has double-escaped selectors, which match no element: " +
            doubleEscaped.collect { "${it.name} (${it.text.count('\\\\')})" }.join(", ") +
            "\nCheck the postcss-selector-parser override in distro/frontend/openmrs-cli/package.json.")
}
log.info("Verified: the app shell CSS has no double-escaped selectors")

def fail(String message) {
    throw new IllegalStateException(message)
}
