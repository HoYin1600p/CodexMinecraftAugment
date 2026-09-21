# Mandatory private reports and Windows-control gaps

Every encountered CMA workflow limitation must be filed privately, not merely
described in chat. Use `scripts/limitations/Report-CmaWorkflowGap.ps1`; it records
the current evidence session automatically, writes one durable JSON report under
`<shadow-workspace>/logs/workflow-gaps/<session>/<id>.json`, and verifies read-back.
It does not contact GitHub, alter the tracked gap list, or require Windows usage
or latest-stable proof. A skipped update check does not skip reporting.

Required fields: `Task`, `Phase`, `Expected`, `Actual`, `AttemptedRoutes`,
`CmaVersion` (use `unknown` when unverified), and `UpdateStatus` (actual check result).
Classify with `Category`: capability, failure, verification, fallback,
known-exemption, or local-setup. `WindowsControl` is not-used, required, used, or
failed. Optional `Workaround`, `SuggestedCapability`, `EvidenceReferences`, and
`RelatedReportId` keep follow-up cheap. A repeat gets a compact current-session
follow-up linked to the earlier ID; do not overwrite earlier reports.

Example (replace observations with task evidence):

```powershell
.\scripts\limitations\Report-CmaWorkflowGap.ps1 `
  -Task 'Verify an expanded item tooltip' -Phase in-client `
  -Expected 'Capture the rendered expanded tooltip' `
  -Actual 'Running schema lacks a held-hover action; visual result unverified' `
  -AttemptedRoutes @('Checked live schema', 'Inspected supported observation actions') `
  -CmaVersion 'observed-version' -UpdateStatus 'no_stable_release' `
  -Category verification -WindowsControl not-used
```

File once the limitation is established, before continuing fallback work when safe;
urgent release/save cleanup comes first. Workarounds and same-task fixes do not
erase the obligation. Verify `filed=true`; finish with `-GapReview reported` and
give the report ID/path in the user handoff. If nothing occurred, explicitly use
`-GapReview no_gaps`. Missing/failed reporting must be disclosed as a blocker.

To inspect new reports, check the shadow `logs/workflow-gaps/` tree as well as the
tracked sanitized list and legacy shadow reports. Private reports are never uploaded.

## Windows fallback and upstream classification

Use normal CMA, its live action schema, Prism/repository scripts and safe command-line
interfaces first. For an established gap, use the compatible Minecraft Control
companion next when it can perform or verify that operation. Windows control is
the last resort only when both routes are unavailable or insufficient. Do not
launch or install anything just to try a fallback without the necessary authority.

Before Windows control:

1. Check `limitations/known-windows-control.md`.
2. Confirm the update check was current unless the user explicitly skipped it.
3. Check the running schema or installed JAR compatibility.
4. Try the narrow structured route that should own the operation.
5. Check the companion's relevant capability; use it to fill the gap if supported,
   then verify cleanup. If it is unavailable or insufficient, record that reason
   before requesting scoped Windows control. Known pre-launch/authentication or
   incompatible-client cases need no doomed companion attempt.

After the mandatory private report, append to the separate sanitized upstream list
only if Windows control was actually necessary and used, and the latest checked
stable CMA still lacks the capability. Use `scripts/limitations/Report-CmaWindowsControlGap.ps1`.
Do not put wishes, convenience fallbacks, local-version gaps, skipped-update
uncertainty, deployment failures, or raw private evidence in that upstream list.
`no_stable_release` prevents confirmed upstream classification, never private filing.

Remote users may prepare and submit a sanitized GitHub issue with `scripts/limitations/Submit-CmaWindowsControlGap.ps1`. Submission requires the user's explicit approval. The tracked JSONL log remains append-only; dispositions are new records. Maintainers decide whether an accepted report becomes a CMA fix or a current known exemption.

Interactive account authentication, MFA/CAPTCHA/consent, and operating-system security prompts may be genuine exemptions. Pre-launch work is not automatically an exemption: Prism discovery, instance resolution, launch, file installation, and process readiness have script routes.
