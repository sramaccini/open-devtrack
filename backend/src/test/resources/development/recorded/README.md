# Recorded webhook deliveries

Events of the code hosts as they sent them, replayed by `DevelopmentApiTest` (ADR-35, issue #94).

- `gitea/` (Gitea 1.24), `forgejo/` (Forgejo 11) and `gitlab/` (GitLab CE 18.5.1): recorded on 3 December 2026 from
  local containers, a repository with a webhook to a recorder. The scenario: a branch `odt-1_the-menu` with a commit
  naming ODT-1 in its body, a pull or merge request «ODT-1 Open the menu», a second commit, the title changed to
  «Open the menu», the merge with the branch deleted. Each `NN-<event>.json` is the body as sent, byte for byte;
  `NN-<event>.headers.json` holds the headers OpenDevTrack reads, the signatures included. The webhooks were made
  with the test secret `recorded-secret`; the addresses are those of the containers (`localhost`).
- `github/`: the examples of `push` and `pull_request` deliveries published by Octokit in
  [`@octokit/webhooks-examples`](https://github.com/octokit/webhooks) 7.6.1 (MIT licence, Copyright (c) 2018 Octokit
  contributors). They name no key: the test puts one in before signing them.
