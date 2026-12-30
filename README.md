# fkl-agent

Frontend-Killer device agent — the desktop agent that runs on a player's device and connects to a Frontend-Killer (FK) instance through the [`fkl-sdk`](https://github.com/fansmall2008/fkl-sdk) client library.

## Repository layout

| Path | Description |
| --- | --- |
| [`docs/agent-api-v1.md`](docs/agent-api-v1.md) | Agent API v1 contract copy (single source of truth lives with FK and [`fkl-sdk`](https://github.com/fansmall2008/fkl-sdk)) |

## Agent overview

- Runs on the player's device: local emulator configuration and launching, game browsing, local caching (original file names preserved)
- Accesses FK exclusively through `fkl-sdk` (Agent API `protocol: "v1"`)
- Zero shared code with FK internals — depends only on the contract and `fkl-sdk`

## Status

- [x] Repository skeleton and Agent API v1 contract copy
- [ ] Agent implementation (planned)

## Related

- [fkl-sdk](https://github.com/fansmall2008/fkl-sdk) — Agent SDK client library and protocol contract
- [Frontend-Killer](https://github.com/fansmall2008/Frontend-Killer) — FK main application (implements the server side of the Agent API)

## License

[MIT](LICENSE)
