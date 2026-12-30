# SPDX-License-Identifier: Apache-2.0
#
# Wear OS service/activity entry points are declared in the manifest. Play
# Services, AndroidX Watch Face Push and coroutines ship their own consumer
# rules. Wearhyst's wire protocol uses explicit keys, not reflective field
# serialization, so no blanket keeps for application or runtime types.

# WFF DefaultProviderPolicy names these public manifest services literally.
-keepnames class studio.sysrv.wearhyst.runtime.JourneyDataSource
-keepnames class studio.sysrv.wearhyst.runtime.DeadlineDataSource
-keepnames class studio.sysrv.wearhyst.runtime.CalendarWindowDataSource
-keepnames class studio.sysrv.wearhyst.runtime.WaymarkRouteDataSource
