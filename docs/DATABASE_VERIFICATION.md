# Database verification

## 1. Reproduce the checks

From the repository root in PowerShell, start Docker Desktop with its Linux engine and run the verification profile.

```powershell
.\infrastructure\init-local.ps1
docker compose --profile verify run --build --rm verify
```

The profile uses the repository’s pinned PostgreSQL image. Flyway applies the migrations to temporary schemas and the suite removes those schemas when it finishes. The checks cover a populated V2 upgrade, migration replay, forced tenant policies, same-tenant foreign keys, versioned writes, and the 100-contender exclusive allocation race. The booking race is a database correctness check.

## 2. Compare the unread query

The test runs the same predicate the notification center uses.

```sql
EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)
SELECT count(*)
FROM notifications
WHERE tenant_id = $1
  AND recipient_id = $2
  AND read_at IS NULL;
```

1. Migrate a temporary schema to V11. Seed two tenants with one inbox each. Each inbox has 20,000 notifications and 20 unread rows.
2. Run `VACUUM (ANALYZE)` on the fixture table. Connect as `campusos_runtime`, bind the first tenant in a transaction, and check the result is 20. Capture the plan on the same connection.
3. Apply V12 to the same schema and keep the exact rows and query. Repeat the count and plan capture with the same runtime role and tenant. The test checks that the result is still 20 and that PostgreSQL chooses the new partial index.

`ANALYZE` in an `EXPLAIN` statement executes the query. `BUFFERS` reports the pages touched, which helps distinguish a smaller scan from timing noise. The test runs the count first in both cases, so the captured timings reflect warm-cache reads on a synthetic distribution. [PostgreSQL EXPLAIN](https://www.postgresql.org/docs/18/using-explain.html)

## 3. Inspect the evidence

The verification run on PostgreSQL 18.7 returned the same unread count before and after the upgrade.

| Measure | V11 baseline | V12 with unread index |
|---|---:|---:|
| Scan | Sequential scan of `notifications` | Index-only scan on `notifications_unread_by_recipient` |
| Unread notifications counted | 20 | 20 |
| Rows removed by the scan filter | 39,980 | 0 |
| Shared buffer hits during execution | 690 | 2 |
| Shared buffer reads during execution | 0 | 0 |
| Execution time | 1.181 ms | 0.026 ms |

The new index stores only unread rows and restricts the scan to the requested tenant and recipient. The measured index-only scan made zero heap fetches after vacuuming the fixture. Current write activity and the fraction of unread rows can change the plan and timings. The index also needs maintenance when notifications become read. [PostgreSQL partial indexes](https://www.postgresql.org/docs/18/indexes-partial.html) · [PostgreSQL EXPLAIN](https://www.postgresql.org/docs/18/using-explain.html)

The resource lookup used `resource_search` and returned ten rows in 0.069 ms with 12 shared buffer hits. The paired unread comparison and the resource lookup measure query execution under the verification workload.

- `.local/evidence/notification-unread-plan.json` contains the before-and-after plans, measured rows and buffers, and fixture size.
- `.local/evidence/phase3-resource-plan.json` contains the existing resource lookup plan. It selects ten lab resource IDs by tenant, campus, and type after seeding 4,000 resources.
- The [schema design](DATA_MODEL.md) lists the ER relationships, tenant rules, version columns, constraints, and index trade-offs.

## 4. Verify the local upgrade

The existing local schema upgraded from V10 to V12 through Flyway. PostgreSQL reported the new outage foreign key as validated and the unread index present. Running the migrator again found zero pending migrations. The full Java verification profile passed 16 tests.
