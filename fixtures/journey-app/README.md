# Assay journey fixture

A one-screen Android app and two Maestro flows (`.maestro/`), used by `.github/workflows/journeys-e2e.yml` to prove
`assay journeys-run` on an emulator: `greet.yaml` must pass, `checkout-broken-on-purpose.yaml` must fail at its
`assertVisible: "Checkout"` step with a screenshot. Not a security fixture; see `fixtures/sample-repo` for that.
