# Scenarios

Open the dashboard and submit these requirements as an engineer. Select the requested execution mode and inspect each proposal with a separate reviewer token. Use the task detail panel to retrieve the exact reviewed version and patch or evidence digest.

| Scenario | Baseline | Work and validation |
| --- | --- | --- |
| Greenfield | `phase2-seed` | Start with the minimal Boot launcher. Verify the proposed shortener source, database migration and tests. Approve the patch, inspect the new worker results, then review release evidence. |
| Brownfield | `phase2-greenfield` | Inspect Java, API, SQL and data flow changes. The fixture introduces nullable expiration and unique aliases. Existing links stay usable. Enable the injected transient failure to observe retry after change approval. |
| Ambiguous | `phase2-greenfield` | The engine pauses for a human analytics requirement. A deterministic fixture supports the exact answer “Keep the total redirect count exact under 64 concurrent redirects. No additional analytics fields.” Review the updated test and actual build outcomes. Select live mode for independent proposals about other answers. |

To observe selective replanning, revise the architecture after a proposal reaches change review. Impact analysis stays current and the earlier version of the review artifact becomes stale. Compare task versions and audit entries. To observe rollback, cancel as an administrator after apply, or reject the release evidence. Check the restoration audit for the restored workspace digest. Worker databases are disposable; this demo does not reverse migrations against the application database.

The final engineering summary is written after release approval. The engine records actual decisions and test evidence, including whether the chosen execution mode fell back to fixtures. Test identities and actual reviewer identities are separate.
