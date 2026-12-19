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

## In development · job-crons · 19 December 2026

[843aa697e7](https://github.com/akto-api-security/akto/commit/843aa697e793686f706a29a4edfa19dce02f385d) on [feature/traffic-jobs-plan-filter](https://github.com/akto-api-security/akto/tree/feature/traffic-jobs-plan-filter) passed 46 focused tests. The branch was created directly from `temp/new_activate_traffic_jobs` at `24a24c3642` ([PR #7348](https://github.com/akto-api-security/akto/pull/7348)). It supersedes the local draft `feature/job-crons-plan-filter`. The target service is `job-crons`. The separate `traffic-jobs` service stays unchanged.

- Before switching images, reconcile the [four later changes](https://github.com/akto-api-security/akto/compare/24a24c3642...450e587e8f) on `feature/cron_optimisation_jobs` covering posture scoring, OpenAI support, the Wiz integration ID and routine database logging. The current patch includes the posture exclusion and scheduled progress logging changes for posture and tool classification. OpenAI, Wiz and remaining logging differences still require review.
- Test the feature image on `job-crons`. After verification, merge directly into `temp/new_activate_traffic_jobs`, build the base tag from the merge commit, then switch back to that image and verify its digest. No deployment has occurred for this branch.
- First change covers the five-minute `populate-data-types-info` job in job containers. With `ENABLE_CUSTOMER_PLAN_FILTER=true`, plan selection precedes the existing dormant check. Unset or false retains the original selection.
- Hourly `AgentBaseRiskScoreCron` selects only its two existing allowed IDs directly in MongoDB, regardless of the plan flag. The inactive and feature access checks still apply. Verify at most two accounts per scheduled sweep in `agent-base-risk-score-cron` stats.
- Scheduled `ToolClassificationCron` shares the startup and six-hour plan cache with the data-type job. Maintain the list in `PlanAccountFilter.ALLOWED_PLAN_TYPES`. With the flag enabled, 26 of the 53 accounts with both grants passed plan selection in the production snapshot. The other 27 had blank plans. Manual runs retain their existing checks.
- Scheduled `AgenticPostureScoreCron` uses the same cache every six hours and still checks Agentic access. Of 87 accounts with Agentic access passing the MongoDB inactive check, 49 had eligible plans and 38 had blank plans. With filtering enabled, excluded accounts receive no scheduled score or history updates. Manual runs retain existing behavior. The production branch’s API group exclusion is preserved.

## Updating this record

For each rollout, rollback or merge, update the service row and append a history entry. Keep previous entries. Include the UTC time, service, source branch and commit, base branch and fork commit, PR or comparison link, old and new image digests, flag changes, checks and unresolved issues. Record a merge and a production switch separately. If an image lacks build provenance, mark its source SHA unverified.
