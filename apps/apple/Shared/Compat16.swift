// pixelbf: fallbacks that let the iOS sender run on iOS 16.4+ (upstream needs 18).
// Every helper uses the newer system API when it exists, so behaviour on
// current systems is unchanged.
import SwiftUI

// MARK: onChange(of:initial:) with old and new values (iOS 17)

private struct OnChange16<V: Equatable>: ViewModifier {
  let value: V
  let initial: Bool
  let action: (V, V) -> Void
  func body(content: Content) -> some View {
    content
      .onChange(of: value) { [value] next in action(value, next) }
      .onAppear { if initial { action(value, value) } }
  }
}

extension View {
  @ViewBuilder func onChangeCompat<V: Equatable>(
    of value: V, initial: Bool = false, _ action: @escaping (V, V) -> Void
  ) -> some View {
    if #available(iOS 17.0, macOS 14.0, *) {
      onChange(of: value, initial: initial, action)
    } else {
      modifier(OnChange16(value: value, initial: initial, action: action))
    }
  }

  /// `navigationDestination(item:)` (iOS 17).
  @ViewBuilder func navigationDestinationCompat<D: Hashable, C: View>(
    item: Binding<D?>, @ViewBuilder destination: @escaping (D) -> C
  ) -> some View {
    if #available(iOS 17.0, macOS 14.0, *) {
      navigationDestination(item: item, destination: destination)
    } else {
      navigationDestination(isPresented: Binding(
        get: { item.wrappedValue != nil },
        set: { if !$0 { item.wrappedValue = nil } })
      ) {
        if let value = item.wrappedValue { destination(value) }
      }
    }
  }

  @ViewBuilder func symbolReplaceTransitionCompat() -> some View {
    if #available(iOS 17.0, macOS 14.0, *) { contentTransition(.symbolEffect(.replace)) } else { self }
  }

  #if os(iOS)
  @ViewBuilder func searchToolbarCompat() -> some View {
    if #available(iOS 17.1, *) { searchPresentationToolbarBehavior(.avoidHidingContent) } else { self }
  }

  @ViewBuilder func listSectionSpacingCompat(_ spacing: CGFloat) -> some View {
    if #available(iOS 17.0, *) { listSectionSpacing(.custom(spacing)) } else { self }
  }

  @ViewBuilder func circleBorderShapeCompat() -> some View {
    if #available(iOS 17.0, *) { buttonBorderShape(.circle) } else { buttonBorderShape(.capsule) }
  }
  #endif

  /// `containerRelativeFrame(.vertical)` minus an inset (iOS 17). Older systems
  /// approximate the visible height with the screen height less the bars.
  @ViewBuilder func fillsContainerHeightCompat(reserving inset: CGFloat) -> some View {
    if #available(iOS 17.0, macOS 14.0, *) {
      containerRelativeFrame(.vertical) { length, _ in max(0, length - inset) }
    } else {
      #if os(iOS)
      frame(minHeight: max(0, UIScreen.main.bounds.height - 220 - inset))
      #else
      self
      #endif
    }
  }
}

/// `withAnimation(_:_:completion:)` (iOS 17). `duration` covers delay plus animation.
func withAnimationCompat(
  _ animation: Animation, duration: TimeInterval, _ body: () -> Void, completion: @escaping () -> Void
) {
  if #available(iOS 17.0, macOS 14.0, *) {
    withAnimation(animation, body, completion: completion)
  } else {
    withAnimation(animation, body)
    DispatchQueue.main.asyncAfter(deadline: .now() + duration, execute: completion)
  }
}

// MARK: ContentUnavailableView (iOS 17)

private struct UnavailableLabelStyle16: LabelStyle {
  func makeBody(configuration: Configuration) -> some View {
    VStack(spacing: 12) {
      configuration.icon.font(.system(size: 48)).foregroundStyle(.secondary)
      configuration.title
    }
  }
}

struct ContentUnavailableCompat<L: View, D: View, A: View>: View {
  private let label: L
  private let description: D
  private let actions: A

  init(@ViewBuilder label: () -> L, @ViewBuilder description: () -> D, @ViewBuilder actions: () -> A) {
    self.label = label(); self.description = description(); self.actions = actions()
  }

  var body: some View {
    if #available(iOS 17.0, macOS 14.0, *) {
      ContentUnavailableView { label } description: { description } actions: { actions }
    } else {
      VStack(spacing: 8) {
        VStack(spacing: 12) { label }
          .labelStyle(UnavailableLabelStyle16())
          .font(.title2.weight(.bold))
          .multilineTextAlignment(.center)
        description
          .font(.subheadline).foregroundStyle(.secondary)
          .multilineTextAlignment(.center)
        VStack(spacing: 12) { actions }.padding(.top, 8)
      }
      .padding(.horizontal, 32).padding(.vertical, 24)
      .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
  }
}

extension ContentUnavailableCompat where A == EmptyView {
  init(@ViewBuilder label: () -> L, @ViewBuilder description: () -> D) {
    self.init(label: label, description: description, actions: { EmptyView() })
  }
}

extension ContentUnavailableCompat where D == EmptyView {
  init(@ViewBuilder label: () -> L, @ViewBuilder actions: () -> A) {
    self.init(label: label, description: { EmptyView() }, actions: actions)
  }
}

extension ContentUnavailableCompat where D == EmptyView, A == EmptyView {
  init(@ViewBuilder label: () -> L) {
    self.init(label: label, description: { EmptyView() }, actions: { EmptyView() })
  }
}

extension ContentUnavailableCompat where L == Label<Text, Image>, D == Text?, A == EmptyView {
  init(_ title: LocalizedStringKey, systemImage: String, description: Text? = nil) {
    self.init(label: { Label(title, systemImage: systemImage) }, description: { description }, actions: { EmptyView() })
  }

  init<S: StringProtocol>(_ title: S, systemImage: String, description: Text? = nil) {
    self.init(label: { Label(title, systemImage: systemImage) }, description: { description }, actions: { EmptyView() })
  }

  /// The system's "No Results" search placeholder.
  static func search(text: String) -> Self {
    let chinese = Locale.preferredLanguages.first?.hasPrefix("zh") == true
    let title = chinese
      ? (text.isEmpty ? "无结果" : "没有“\(text)”的结果")
      : (text.isEmpty ? "No Results" : "No Results for “\(text)”")
    let note = chinese ? "请检查拼写或尝试新的搜索。" : "Check the spelling or try a new search."
    return Self(label: { Label(title, systemImage: "magnifyingglass") }, description: { Text(verbatim: note) }, actions: { EmptyView() })
  }
}

// MARK: Map with one marker (iOS 17 MapContentBuilder)

#if canImport(MapKit)
import MapKit

private struct MapPin16: Identifiable { let id = 0; let coordinate: CLLocationCoordinate2D }

struct LocationMapCompat: View {
  let coordinate: CLLocationCoordinate2D
  private var region: MKCoordinateRegion {
    MKCoordinateRegion(center: coordinate, span: MKCoordinateSpan(latitudeDelta: 0.008, longitudeDelta: 0.008))
  }
  var body: some View {
    if #available(iOS 17.0, macOS 14.0, *) {
      Map(initialPosition: .region(region)) {
        Marker("preview_location", coordinate: coordinate).annotationTitles(.hidden)
      }.mapStyle(.standard)
    } else {
      Map(coordinateRegion: .constant(region), interactionModes: [],
        annotationItems: [MapPin16(coordinate: coordinate)]) { pin in
        MapMarker(coordinate: pin.coordinate)
      }
    }
  }
}
#endif

// MARK: UIKit

#if os(iOS)
import UIKit

extension UITraitCollection {
  /// `modifyingTraits { $0.userInterfaceLevel = .elevated }` (iOS 17).
  var elevatedCompat: UITraitCollection {
    UITraitCollection(traitsFrom: [self, UITraitCollection(userInterfaceLevel: .elevated)])
  }
}

extension UIImage {
  /// HDR gain-map images are reported from iOS 17; older systems decode SDR.
  var isHighDynamicRangeCompat: Bool {
    if #available(iOS 17.0, *) { return isHighDynamicRange }
    return false
  }
}

extension CGImage {
  var contentHeadroomCompat: Float {
    if #available(iOS 18.0, *) { return contentHeadroom }
    return 0
  }
  func copyCompat(headroom: Float) -> CGImage? {
    if #available(iOS 18.0, *) { return CGImageCreateCopyWithContentHeadroom(headroom, self) }
    return nil
  }
}

#if !BACKUPDUCK_WIDGET
extension UITabBarController {
  var isTabBarHiddenCompat: Bool {
    if #available(iOS 18.0, *) { return isTabBarHidden }
    return tabBar.isHidden
  }
  func setTabBarHiddenCompat(_ hidden: Bool, animated: Bool) {
    if #available(iOS 18.0, *) { setTabBarHidden(hidden, animated: animated) } else { tabBar.isHidden = hidden }
  }
}
#endif
#endif
