# Dashboard cron deployments

[Current tracker on GitHub](https://github.com/akto-api-security/akto/blob/docs/cron-deployments/CRON_DEPLOYMENTS.md) · Maintained on `docs/cron-deployments`

Production check on 19 December 2026 at 08:01 UTC (13:31 IST). All four containers were running with zero restarts. This is a point-in-time record. Confirm the running digest before changing a service.

## Running services and merge targets

| Compose service | Branch matching the running image tag | Base branch and merge target | Base tip at check | Plan filter | Plan-filter merge status |
|---|---|---|---|---|---|
| `important-crons` | [feature/user-analysis-plan-filter](https://github.com/akto-api-security/akto/tree/feature/user-analysis-plan-filter) | [temp/temp_run_important_crons](https://github.com/akto-api-security/akto/tree/temp/temp_run_important_crons) | `815450e2be` | true | [Deployed on feature branch, merge pending](https://github.com/akto-api-security/akto/compare/temp/temp_run_important_crons...feature/user-analysis-plan-filter) |
| `job-crons` | [feature/cron_optimisation_jobs](https://github.com/akto-api-security/akto/tree/feature/cron_optimisation_jobs) | `feature/cron_optimisation_jobs` | `450e587e8f` | unset | No plan-filter rollout |
| `traffic-jobs` | [temp/activate_traffic_jobs](https://github.com/akto-api-security/akto/tree/temp/activate_traffic_jobs) | `temp/activate_traffic_jobs` | `991386ca5b` | unset | No plan-filter rollout |
| `mismatch-cleanup` | [temp/cleanup-job](https://github.com/akto-api-security/akto/tree/temp/cleanup-job) | `temp/cleanup-job` | `9480787e47` | unset | No plan-filter rollout |

The image repository is `aktosecurity/akto-api-security-dashboard`. These images have no Git revision label. Branch names come from the build tags and rollout record. The base tips above are Git references at the time of inspection. Use the digests below to identify the exact deployed artifacts.

| Service | Running tag | Observed repository digest | Started (UTC) |
|---|---|---|---|
| important-crons | `a-feature-user-analysis-plan-filter` | `sha256:bd57783db4acd06ca581c25ee803e7fdb27d00653179b1e547b2fde40b4f19d1` | 2026-12-19 07:43:30 |
| job-crons | `a-feature-cron-optimisation-jobs` | `sha256:af7e46c744a3316f6fe9a3ff84a5d4436acdb5226819099deb3d9b434e09fe81` | 2026-12-19 03:54:50 |
| traffic-jobs | `a-temp-activate-traffic-jobs` | `sha256:5aa99ccfd4bdd899b812435fd821b79fdff3ac088a3008ac1d89ec6ecc45a158` | 2026-12-19 03:56:08 |
| mismatch-cleanup | `a-temp-cleanup-job` | `sha256:260d205fad58205763ac06d146369809527acc3609e35920f8687e6490f55000` | 2026-12-16 23:22:40 |

## Rollout history

### 2026-12-19 07:43:30 UTC · important-crons

- **Source** — [fc8fc22d83](https://github.com/akto-api-security/akto/commit/fc8fc22d83180e7d19bb62cd074a515c582f3e3b) on `feature/user-analysis-plan-filter`, branched from [815450e2be](https://github.com/akto-api-security/akto/commit/815450e2be88a91303dbb70270b22dc54a4100b8) on `temp/temp_run_important_crons`. The feature commit is the intended build source. The WAR contained the filter and runtime logs confirmed it was active.
- **Change** — Set `ENABLE_CUSTOMER_PLAN_FILTER=true` on this service alone. Each JVM loads distinct account IDs from `billing.organizations` before starting the selected jobs and refreshes every six hours. Included plans are `Enterprise`, `Professional`, `Trial` and `TRIAL`. Existing inactive and dormant checks still apply. A lookup failure pauses filtered work and retries after one minute.
- **Verification** — 35 focused tests passed. The cache loaded 114 IDs. MCP visited 113 eligible accounts, down from 7,529. The data-type refresh processed 54 and skipped 59 dormant accounts. Overall MongoDB load improvement remains unconfirmed.
- **Open risks** — In a three-hour pre-deployment sample, one of nine accounts with ES results had a blank plan and agent traffic access. Its 117 records fell outside the filter. Check that exclusion before extending the rollout. The first UserAnalysis pass exceeded ten minutes. MCP enum errors appeared before and after deployment.
- **Rollback** — Previous tag `a-temp-temp-run-important-crons`, digest `sha256:21f167b8f75fec072bfb0e119db496160de19faaa96f7818cbf54d86a6032b45`, flag unset. Restore only this service's previous image and flag, recreate it and verify the digest. Setting the flag false on the feature image also restores the previous account selection.
- **Merge** — Target `temp/temp_run_important_crons`. After merge, record the merge SHA, deploy the rebuilt base image and verify the running digest before marking the service back on its base branch.

## Updating this record

For each rollout, rollback or merge, update the service row and append a history entry. Keep previous entries. Include the UTC time, service, source branch and commit, base branch and fork commit, PR or comparison link, old and new image digests, flag changes, checks and unresolved issues. Record a merge and a production switch separately. If an image lacks build provenance, mark its source SHA unverified.
