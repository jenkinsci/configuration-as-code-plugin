# HTTP API

The plugin exposes its features over HTTP so that scripts and tools can check, apply, reload and export
configurations without the web UI. This page lists the endpoints the plugin provides.

## Authentication and CSRF

Except for the token reload endpoint and the merge strategy list, every endpoint needs an authenticated user
with the permission listed below. Use the username and an [API token](https://www.jenkins.io/doc/book/using/remote-access-api/)
of that user. Requests authenticated with an API token do not need a CSRF crumb. If you authenticate another
way (for example with a session cookie), `POST` requests must include a valid crumb.

The main endpoints live under the plugin's management page, which Jenkins serves at both
`JENKINS_URL/configuration-as-code/` and `JENKINS_URL/manage/configuration-as-code/`. The examples below use the
first form.

## Summary

| Endpoint | Method | Permission | Purpose |
|----------|--------|------------|---------|
| [`/configuration-as-code/check`](#check-a-configuration) | `POST` | Overall/SystemRead | Validate YAML from the request body without applying it |
| [`/configuration-as-code/configure`](#apply-a-configuration) | `POST` | Overall/Administer | Apply YAML from the request body |
| [`/configuration-as-code/apply`](#apply-a-configuration) | `POST` | Overall/Administer | Apply YAML from the request body (older endpoint) |
| [`/configuration-as-code/reload`](#reload-the-configured-sources) | `POST` | Overall/Manage | Reload the configured sources |
| [`/configuration-as-code/replace`](#replace-the-configuration-source) | `POST` | Overall/Administer | Change the configuration source and apply it |
| [`/reload-configuration-as-code/`](#reload-with-a-token) | `POST` | Reload token | Reload the configured sources without a Jenkins user |
| [`/configuration-as-code/export`](#export-the-current-configuration) | `POST` | Overall/SystemRead | Download the current configuration as YAML |
| [`/configuration-as-code/viewExport`](#export-the-current-configuration) | `POST` | Overall/SystemRead | Show the current configuration as an HTML page |
| [`/configuration-as-code/schema`](#json-schema) | `GET` | Overall/SystemRead | Download the JSON schema |
| [`/configuration-as-code/reference`](#reference-documentation) | `GET` | Overall/SystemRead | Show the HTML reference of all configurators |
| [`/cascMergeStrategy`](#merge-strategies) | `GET` | None | List the available merge strategies |
| [`/job/NAME/configuration-as-code-export/downloadYaml`](#export-a-single-item) | `POST` | Job/ExtendedRead | Download the YAML of a single item |

When a reload or apply is already running, the endpoints that change the configuration (`configure`, `apply`,
`reload`, `replace` and the token reload) return `409 Conflict`. See
[Concurrent reloads](./configurationReload.md#concurrent-reloads).

## Check a configuration

`POST /configuration-as-code/check`

Validates the YAML sent in the request body without applying it. Requires Overall/SystemRead. Variables such as
`${SECRET}` are resolved only when the caller has Overall/Administer; for other users the check runs without
resolving them.

The response is a JSON array. It is empty (`[]`) when the configuration is valid. Otherwise each entry has a
`line` (or `-1` when unknown) and a `message`. Configuration and parsing errors return `400 Bad Request` with
the same format.

```sh
curl -X POST -u "user:API_TOKEN" \
  -H "Content-Type: application/yaml" \
  --data-binary @jenkins.yaml \
  "JENKINS_URL/configuration-as-code/check"
```

See also [Configuration Validation](./configurationCheck.md).

## Apply a configuration

`POST /configuration-as-code/configure`

Applies the YAML sent in the request body. Requires Overall/Administer.

| Status | Body |
|--------|------|
| `200` | `Configuration successfully applied.` (plain text) |
| `400` | JSON array with one `{"line": -1, "message": "..."}` entry, when the body is empty or the configuration fails |
| `403` | The user does not have Overall/Administer |
| `409` | JSON array with the "reload already in progress" message |

```sh
curl -X POST -u "admin:API_TOKEN" \
  --data-binary @jenkins.yaml \
  "JENKINS_URL/configuration-as-code/configure"
```

`POST /configuration-as-code/apply` does the same with the same permission, but returns an empty response on
success and does not turn configuration errors into a JSON response. Prefer `configure` in new scripts.

## Reload the configured sources

`POST /configuration-as-code/reload`

Reloads the configuration from the sources Jenkins was started with (or the last ones set with `replace`).
Requires Overall/Manage. This endpoint backs the "Reload existing configuration" button, so it answers like
the UI: on success it redirects (`302`) to the plugin page, and on a configuration error it renders an HTML
error page.

```sh
curl -X POST -u "admin:API_TOKEN" "JENKINS_URL/configuration-as-code/reload"
```

## Replace the configuration source

`POST /configuration-as-code/replace`

Sets a new configuration source and applies it. Requires Overall/Administer. Send the source as the form
parameter `_.newSource`: a file path or URL on the controller, or several of them separated by commas. Each
source must exist and the configuration must pass validation before it is applied; the new path is then saved
in the plugin's global configuration. If the parameter is empty, the existing sources are reloaded. Like
`reload`, this endpoint redirects to the plugin page on success and renders an HTML error page on failure.

```sh
curl -X POST -u "admin:API_TOKEN" \
  --data-urlencode "_.newSource=/var/jenkins_home/casc/jenkins.yaml" \
  "JENKINS_URL/configuration-as-code/replace"
```

## Reload with a token

`POST /reload-configuration-as-code/?casc-reload-token=TOKEN`

Reloads the configured sources without a Jenkins user account. It is disabled unless a token is set with the
`CASC_RELOAD_TOKEN` environment variable or the `casc.reload.token` system property (the environment variable
wins). No CSRF crumb is needed. Note the trailing slash in the URL.

| Status | Meaning |
|--------|---------|
| `200` | The configuration was reloaded |
| `401` | The token is missing or wrong |
| `404` | Token reload is not enabled |
| `409` | A reload is already in progress (JSON error) |
| `500` | The configuration failed to apply (JSON error with the message) |

```sh
curl -X POST "JENKINS_URL/reload-configuration-as-code/?casc-reload-token=TOKEN"
```

See [Triggering Configuration Reload](./configurationReload.md) for how to keep the token off the command line.

## Export the current configuration

`POST /configuration-as-code/export`

Returns the current configuration as YAML (`application/x-yaml`, as the attachment `jenkins.yaml`). Requires
Overall/SystemRead.

```sh
curl -X POST -u "user:API_TOKEN" -o jenkins.yaml "JENKINS_URL/configuration-as-code/export"
```

`POST /configuration-as-code/viewExport` produces the same export with the same permission, but as an HTML page
for the browser.

Read [Exporting configurations](./configExport.md) for what is exported and how secrets are handled.

## JSON schema

`GET /configuration-as-code/schema`

Returns a JSON schema for this instance's configuration (`application/json`). Requires Overall/SystemRead,
unless the system property `io.jenkins.plugins.casc.allowAnonymousSchema` is set to `true`, which lets anyone
read it.

```sh
curl -u "user:API_TOKEN" -o schema.json "JENKINS_URL/configuration-as-code/schema"
```

See [Validating configurations](./jsonSchema.md).

## Reference documentation

`GET /configuration-as-code/reference`

Returns an HTML page that documents every configurator and attribute available on this instance. Requires
Overall/SystemRead.

## Merge strategies

`GET /cascMergeStrategy`

Lists the merge strategies that can be used when several YAML files are loaded. No permission is needed. The
response looks like `{"status": "ok", "data": [{"name": "errorOnConflict"}, {"name": "override"}]}`.

```sh
curl "JENKINS_URL/cascMergeStrategy"
```

See [Merge Strategy](./mergeStrategy.md).

## Export a single item

`POST /job/NAME/configuration-as-code-export/downloadYaml`

Returns the YAML of a single item as an attachment named after the item (`name-jcasc.yaml`). Requires
Job/ExtendedRead on that item. The action is only present for item types that have an item configurator;
this plugin provides one for freestyle jobs. For an item inside a folder, use the item's full URL, for example
`/job/FOLDER/job/NAME/`. `GET /job/NAME/configuration-as-code-export/` shows the same YAML as an HTML page.

```sh
curl -X POST -u "user:API_TOKEN" -o item.yaml \
  "JENKINS_URL/job/NAME/configuration-as-code-export/downloadYaml"
```
