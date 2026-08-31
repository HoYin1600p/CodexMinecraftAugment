# Windows control and capability gaps

Use Windows control only when CMA, its live action schema, Prism/repository scripts, and safe command-line interfaces cannot perform the required operation.

Before Windows control:

1. Check `limitations/known-windows-control.md`.
2. Confirm the update check was current unless the user explicitly skipped it.
3. Check the running schema or installed JAR compatibility.
4. Try the narrow structured route that should own the operation.

After Windows control, append a gap only if Windows control was actually necessary and the latest checked stable CMA still lacks the capability. Use `scripts/limitations/Report-CmaWindowsControlGap.ps1`. Do not add wishes, convenience fallbacks, local-version gaps, skipped-update uncertainty, deployment failures, or raw private evidence.

Remote users may prepare and submit a sanitized GitHub issue with `scripts/limitations/Submit-CmaWindowsControlGap.ps1`. Submission requires the user's explicit approval. The tracked JSONL log remains append-only; dispositions are new records. Maintainers decide whether an accepted report becomes a CMA fix or a current known exemption.

Interactive account authentication, MFA/CAPTCHA/consent, and operating-system security prompts may be genuine exemptions. Pre-launch work is not automatically an exemption: Prism discovery, instance resolution, launch, file installation, and process readiness have script routes.
