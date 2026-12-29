# Toolkit API

Reusable Kotlin orchestration API for a separate phone application. Apache-2.0. The caller supplies authenticated catalogue transport, the selected watch profile, a protected stable signing identity and local output location. The toolkit verifies raw resources, selects a compatible WFF target, performs reversible optimization and compiles a resource-only APK.

Wearhyst itself uses Awa's signed WHC route. The generic API provides no application UI, network session, platform signing credentials or installation permission. Run builds on a background worker and use the caller's explicit authorization for deployment.

- [Integration example and cancellation](../../docs/API.md)
- [Architecture and target mapping](../../docs/ARCHITECTURE.md)
- [FastWWF](../FastWWF/README.md), [Pack](../pack/README.md), [Catalogue API](../catalogue-api/README.md)
