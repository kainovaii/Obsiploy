<p align="center">
  <a href="https://obsidian-java.com/" target="_blank">
    <img src="https://obsidian-java.com/assets/img/logo.png" width="300" alt="Obsidian Framework">
  </a>
</p>

<p align="center">
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-yellow.svg" alt="License: MIT">
  </a>
  <a href="https://www.oracle.com/java/">
    <img src="https://img.shields.io/badge/Java-17+-orange.svg" alt="Java 17+">
  </a>
  <a href="https://github.com/obsidian-framework">
    <img src="https://img.shields.io/badge/Built%20with-Obsidian-red.svg" alt="Built with Obsidian">
  </a>
</p>

<p align="center">
  <b>Obsiploy</b> is a self-hosted mini-PaaS built on the Obsidian framework.
  Point it at a Git repository, hit <i>Deploy</i>, and it builds your Dockerfile, starts the container, health-checks it and routes traffic to it through Caddy.
</p>

---

## Features

- **Git to container** — shallow clone, `docker build`, `docker run` on a dedicated Docker network
- **Safe rollouts** — the new container must pass its health check before the old one is removed
- **Automatic routing** — one generated Caddy snippet per app, with an optional reload command
- **Live logs and metrics** — build output, container stdout/stderr, CPU, memory and restarts
- **Deployment control** — list, filter, break and delete deployments
- **No JavaScript to write** — the UI is built with Obsidian LiveComponents
- **REST API** — everything the UI does is also available over HTTP

## Requirements

- Java 17+ and Maven
- Docker (the user running Obsiploy must be able to use the `docker` CLI)
- Git
- [Caddy](https://caddyserver.com/) — optional, only for domain routing

## Caddy

Each successful deploy writes `<slug>.caddy` into the routes directory:

```caddy
my-site.example.com {
    reverse_proxy paas-my-site-ab12cd34:8080
}
```

Import that directory from your Caddyfile (`import /path/to/routes/*.caddy`) and put Caddy on the same Docker network as your apps. To reload Caddy automatically after every change:

```bash
export CADDY_RELOAD_CMD="docker exec caddy caddy reload --config /etc/caddy/Caddyfile"
```

## Deployment lifecycle

```
QUEUED → BUILDING → STARTING → RUNNING
                  ↘           ↘
                    FAILED       BROKEN (stopped manually)
```

## Security

Obsiploy runs `git` and `docker` on the host and builds code from the repositories you give it. Don't expose it to the internet without authentication and TLS, only deploy repositories you trust, and control who can register an account.

## Documentation

Obsidian framework documentation: [obsidian-java.com/docs](https://obsidian-java.com/docs)

## License

MIT © [KainoVaii](https://github.com/kainovaii)