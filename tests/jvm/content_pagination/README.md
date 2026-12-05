# Native pagination checks

Run the standard Gradle unit tests or select the two fixture classes:

```powershell
.\gradlew.bat testDebugUnitTest --tests '*paginationfixture.*' --no-daemon
```

The debug test source set runs JVM scenarios using generated copies of the production OwnerPanel, ListUpdates, LoadMoreTrigger, RefreshableList and OfflineStore. Their bodies are kept intact while the generator puts them in a dedicated package and redirects the Android boundaries to the fixture. The remaining production classes, including OwnerWall, OwnerPayload, LoadMoreGuard and DurableTextFile, are used directly. The fixture drives scroll, timeout, footer retry, refresh and file I/O. It models list commits synchronously. Android rendering, asynchronous RecyclerView diff behavior and actual WebView remain device tests.
