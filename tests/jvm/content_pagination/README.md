# Native pagination checks

The checks compile production OwnerPanel, OwnerPayload, OwnerWall, ListUpdates, LoadMoreTrigger and RefreshableList. The fixture replaces Android widgets, asynchronous layout, logging and resource IDs at the boundaries. Run the existing Gradle tests as well. This harness dispatches native scroll events and simulates timeout and footer tap.

From the repo root, with Kotlin CLI, JDK 17 and a path to the org.json JAR used in Gradle:

```powershell
$src = 'app/src/main/java/com/example/vkweb'
$code = @(
    'owner/OwnerPanel.kt', 'owner/OwnerActions.kt', 'owner/OwnerRow.kt', 'owner/OwnerModels.kt',
    'owner/OwnerPath.kt', 'owner/OwnerWall.kt', 'owner/PostMerge.kt', 'config/AppConfig.kt',
    'config/Tab.kt', 'config/SafeUrls.kt', 'config/VkIds.kt', 'text/RuPlural.kt', 'ui/SliderSteps.kt',
    'people/PeopleModels.kt', 'people/PeopleFormat.kt', 'offline/ImageKey.kt', 'offline/ListMerge.kt',
    'ui/LoadMoreTrigger.kt', 'ui/LoadMoreGuard.kt', 'ui/ListUpdates.kt', 'ui/RefreshableList.kt'
) | ForEach-Object { Join-Path $src $_ }
$checks = Get-ChildItem tests/jvm/content_pagination -Filter '*.kt' | ForEach-Object FullName
$paginationJar = Join-Path ([System.IO.Path]::GetTempPath()) 'vk-pagination-checks.jar'
kotlinc -jvm-target 17 -cp $orgJsonJar -include-runtime -d $paginationJar @code @checks
java -cp "$paginationJar;$orgJsonJar" PaginationChecksKt
```

For separate negative controls, point the compile list at the agreed base, excluding the new OwnerWall file because the base has no reference to it. Run the same harness with arguments `decode`, `interface` or `music`. The two Owner controls must fail independently: `decode` reads only 300 of 1010 posts, and `interface` merges exactly 290 + 10 before checking for a native continuation request.
