import ActivityKit
import SwiftUI
import WidgetKit

@main struct BackupWidgetBundle: WidgetBundle {
  var body: some Widget { BackupActivityWidget() }
}
struct BackupActivityWidget: Widget {
  var body: some WidgetConfiguration {
    ActivityConfiguration(for: BackupActivityAttributes.self) { context in
      BackupActivityCard(attributes: context.attributes, state: context.state, stale: context.isStale)
        .widgetURL(context.attributes.url)
    } dynamicIsland: { context in
      DynamicIsland {
        DynamicIslandExpandedRegion(.center) {
          BackupActivityCard(attributes: context.attributes, state: context.state, stale: context.isStale)
        }
      } compactLeading: {
        BackupActivityRing(state: context.state, stale: context.isStale, compact: true)
          .frame(width: DuckSpacing.large, height: DuckSpacing.large)
      } compactTrailing: {
        BackupActivityCompactCount(state: context.state, stale: context.isStale)
      } minimal: {
        BackupActivityRing(state: context.state, stale: context.isStale, compact: true)
          .frame(width: DuckSpacing.large, height: DuckSpacing.large)
      }
      .widgetURL(context.attributes.url)
      .keylineTint(DuckRole.accent)
    }
  }
}
