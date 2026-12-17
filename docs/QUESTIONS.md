# Questions

1. **Should the first push publish a release?** Both signing secrets have been repository secrets since 2026-12-17, and `version.properties` is new on `main`, so the first push starts the release workflow and publishes v0.1.0 without asking anybody. The minified app passed the [smoke test](SMOKE.md) on the device image; nothing that needs an account has run.
   - *Recommended answer:* create the environment `release` with a required reviewer before the push, and approve the job after signing in once on a device image (PLAN 4).
2. **Should the agreement in the panel name each mode's privacy consequence?** The table in the README is written for that.
   - *Recommended answer:* yes, with `anonymous` offered first and `microg` only after the owner added an account there.
3. **May the store add free apps to the owner's Google library?** Play requires it for a download with an account.
   - *Recommended answer:* yes; the README says so.
4. **Are on-demand asset packs needed?** Some large games load packs through the Play Store app at run time; the store does not fetch them.
   - *Recommended answer:* wait until an app that the owner needs asks for it.
