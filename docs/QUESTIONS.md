# Questions

1. **Who adds the signing secrets?** The release workflow needs `POPCAN_SIGNING_KEY_PK8_B64` and `POPCAN_SIGNING_CERT_PEM_B64`, for the certificate `7e7446d3...3092d`. As repository secrets they work at once; as secrets of the environment `release` the first job, which looks whether they exist, would not see them.
   - *Recommended answer:* repository secrets, as in `services`, and a required reviewer on the environment `release`.
2. **Should the agreement in the panel name each mode's privacy consequence?** The table in the README is written for that.
   - *Recommended answer:* yes, with `anonymous` offered first and `microg` only after the owner added an account there.
3. **May the store add free apps to the owner's Google library?** Play requires it for a download with an account.
   - *Recommended answer:* yes; the README says so.
4. **Are on-demand asset packs needed?** Some large games load packs through the Play Store app at run time; the store does not fetch them.
   - *Recommended answer:* wait until an app that the owner needs asks for it.
