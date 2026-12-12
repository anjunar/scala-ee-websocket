# Contributing to Scala EE WebSocket

Questions, bug reports and pull requests are welcome, from people who use Scala EE WebSocket as much as from people
who want to work on it.

## Questions, bugs and ideas

- A question, or an idea to talk over: [Discussions](https://github.com/anjunar/scala-ee-websocket/discussions).
- A bug, or a proposal that is concrete: [an issue](https://github.com/anjunar/scala-ee-websocket/issues/new/choose).
  The forms ask for what is needed to reproduce it.
- A vulnerability: never in public, but as [SECURITY.md](SECURITY.md) describes.

Write where the problem shows. If its cause is in another member of the family, the issue is moved there.

## Before a larger change

Open an issue or a discussion first, so that the work is not done twice or in a direction the project cannot take.
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) holds the design and the reasons for it, with numbered decisions. A
change that departs from a decision says so and changes the document too.

## Building and testing

[Building from source](README.md#building-from-source) in the README names the tools and the commands. `master` builds
on Scala EE Servlet as 1.1.0-SNAPSHOT; until 1.1.0 is on Maven Central, publish it from its own `master` first
(`sbt publishAllLocal`).

There is no continuous integration in this repository yet. Run the README's checks that your change touches, and name
them in the pull request with the platform you ran them on.

## Pull requests

- Branch from `master`, which becomes the first release (1.1.0).
- A fix brings a test that fails without it. A new feature brings tests for every platform its module is built for.
- From the first release on, the public API stays binary and TASTy compatible, which `sbt apiCheck` checks with MiMa
  and TASTy-MiMa.
- Library code uses no run-time reflection and no class loading by name: what the code has to know about classes comes
  from Scala EE Reflection at build time.
- A change that a user notices gets an entry at the top of [CHANGELOG.md](CHANGELOG.md), under the version that is not
  released yet.
- Code, comments, commit messages and documents are in English. There is no formatter: keep to the style of the file
  you change.
- One pull request, one subject. Say what changes for a user and why, not only what the code does.

## Licence

Scala EE WebSocket is under the [MIT licence](LICENSE). By contributing you agree that your contribution is under the
same licence.
