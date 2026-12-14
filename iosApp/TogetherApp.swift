import Combine
import CoreLocation
import MapboxCommon
import MapboxMaps
import Security
import SwiftUI
import TogetherKit
import UIKit
import UserNotifications

// The map and a minimized trip can be visible together. Keep monitoring until both are done.
@MainActor
enum MapBattery {
    private static var users = 0
    private static var alreadyEnabled = false

    static func begin() {
        if users == 0 {
            alreadyEnabled = UIDevice.current.isBatteryMonitoringEnabled
            UIDevice.current.isBatteryMonitoringEnabled = true
        }
        users += 1
    }

    static func end() {
        users -= 1
        if users == 0 { UIDevice.current.isBatteryMonitoringEnabled = alreadyEnabled }
    }

    static var percent: Int32 {
        let level = UIDevice.current.batteryLevel
        return level >= 0 ? Int32((level * 100).rounded()) : -1
    }
}

private final class PersonMarker: UIView {
    private let portrait = UIImageView()
    private let frameView = UIView()
    private let initial = UILabel()
    private let caption = UILabel()
    private let charge = UILabel()
    var onTap: (() -> Void)?
    private let dot = UIView()
    private let gradient = CAGradientLayer()
    private var photoURL: String?
    private var photoTask: URLSessionDataTask?
    private let own: Bool

    init(own: Bool) {
        self.own = own
        super.init(frame: CGRect(x: 0, y: 0, width: 136, height: 104))
        isUserInteractionEnabled = !own
        isAccessibilityElement = true
        if !own {
            accessibilityTraits = .button
            accessibilityHint = "Показать подробности"
            addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapped)))
        }
        layer.shadowOffset = CGSize(width: 0, height: 2)
        layer.shadowRadius = 4
        layer.shadowOpacity = 0.2
        frameView.frame = CGRect(x: 42, y: own ? 9 : 43, width: 52, height: 52)
        frameView.layer.cornerRadius = 19
        frameView.layer.cornerCurve = .continuous
        addSubview(frameView)
        portrait.frame = frameView.bounds.insetBy(dx: 3, dy: 3)
        portrait.contentMode = .scaleAspectFill
        portrait.layer.cornerRadius = 16
        portrait.layer.cornerCurve = .continuous
        portrait.clipsToBounds = true
        frameView.addSubview(portrait)
        gradient.frame = portrait.bounds
        gradient.startPoint = .zero
        gradient.endPoint = CGPoint(x: 1, y: 1)
        portrait.layer.addSublayer(gradient)
        initial.frame = portrait.bounds
        initial.font = .systemFont(ofSize: 21, weight: .heavy)
        initial.textColor = .white
        initial.textAlignment = .center
        portrait.addSubview(initial)
        caption.font = .systemFont(ofSize: 12, weight: .bold)
        caption.textAlignment = .center
        caption.numberOfLines = 2
        caption.layer.cornerRadius = 8
        caption.layer.cornerCurve = .continuous
        caption.clipsToBounds = true
        addSubview(caption)
        charge.font = .systemFont(ofSize: 10, weight: .heavy)
        charge.textAlignment = .center
        charge.layer.cornerRadius = 7
        charge.layer.cornerCurve = .continuous
        charge.clipsToBounds = true
        charge.frame = CGRect(x: 77, y: own ? 8 : 76, width: 39, height: 18)
        addSubview(charge)
        dot.frame = CGRect(x: 62, y: own ? 0 : 92, width: 12, height: 12)
        dot.layer.cornerRadius = 6
        dot.layer.borderWidth = 2
        addSubview(dot)
    }

    @objc private func tapped() { onTap?() }

    override func accessibilityActivate() -> Bool {
        guard let onTap else { return false }
        onTap()
        return true
    }

    override var intrinsicContentSize: CGSize { CGSize(width: 136, height: 104) }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    func apply(name: String, avatarURL: String?, pink: Bool, dark: Bool, details: MapPointDetails?) {
        func color(_ rgb: Int) -> UIColor {
            UIColor(red: CGFloat(rgb >> 16) / 255, green: CGFloat(rgb >> 8 & 255) / 255,
                    blue: CGFloat(rgb & 255) / 255, alpha: 1)
        }
        let surface = dark ? color(pink ? 0x39182f : 0x182343) : .white
        let hues = own == pink ? [0xff8489, 0xe52364, 0xa72bb5] : [0x52beff, 0x255eed, 0x7144ed]
        gradient.colors = hues.map { color($0).cgColor }
        frameView.backgroundColor = surface
        dot.backgroundColor = color(hues[1])
        dot.layer.borderColor = surface.cgColor
        initial.text = name.first.map { String($0).uppercased() } ?? "Я"
        let title = own ? "Я" : name
        let single = details?.activity == nil
        let label = NSMutableAttributedString(string: title, attributes: [
            .font: UIFont.systemFont(ofSize: 12, weight: .bold),
            .foregroundColor: dark ? UIColor.white : color(0x171b31)
        ])
        if let status = details?.activity {
            let ink = dark ? color(pink ? 0xffb5c7 : 0xa2c5ff) : color(pink ? 0xb61950 : 0x214dc8)
            label.append(NSAttributedString(string: "\n" + status, attributes: [
                .font: UIFont.systemFont(ofSize: 11, weight: .semibold),
                .foregroundColor: details?.stale == true ? (dark ? color(0xc9c9d6) : color(0x595c72)) : ink
            ]))
        }
        caption.attributedText = label
        caption.backgroundColor = surface
        let width = min(136, max(32, ceil(caption.intrinsicContentSize.width) + 16))
        caption.frame = CGRect(x: (136 - width) / 2, y: own ? 64 : (single ? 19 : 0),
                               width: width, height: single ? 21 : 40)
        charge.text = details?.batteryLabel
        charge.isHidden = charge.text == nil
        let low = (details?.batteryPercent?.intValue ?? 100) <= 20
        charge.backgroundColor = details?.stale == true ? color(0x52596c) : color(low ? 0xc42247 : 0x087654)
        charge.textColor = .white
        accessibilityLabel = [own ? "Моя метка" : name, details?.activity, details?.accessibleBattery]
            .compactMap { $0 }.joined(separator: ", ")
        guard photoURL != avatarURL else { return }
        photoURL = avatarURL
        photoTask?.cancel()
        portrait.image = nil
        gradient.isHidden = false
        initial.isHidden = false
        guard let avatarURL, let url = URL(string: avatarURL), url.scheme == "https" else { return }
        photoTask = URLSession.shared.dataTask(with: url) { [weak self] data, _, _ in
            guard let data, let image = UIImage(data: data) else { return }
            DispatchQueue.main.async {
                guard let self, self.photoURL == avatarURL else { return }
                self.portrait.image = image
                self.gradient.isHidden = true
                self.initial.isHidden = true
            }
        }
        photoTask?.resume()
    }
}

private final class TogetherMapViewController: UIViewController, CLLocationManagerDelegate, GestureManagerDelegate {
    private enum LocationRequest { case idle, permission, fix, tracking }

    private var isDark: Bool
    private var isActive: Bool
    private var isDemo: Bool
    private var accentHex: String

    init(mode: String, visibility: String, accentHex: String) {
        isDark = mode == "dark"
        isActive = visibility != "hidden"
        isDemo = visibility == "demo"
        self.accentHex = accentHex
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("Use init(mode:visibility:accentHex:)") }

    private var marker: ViewAnnotation?
    private var partnerMarker: ViewAnnotation?
    private let ownPin = PersonMarker(own: true)
    private let partnerPin = PersonMarker(own: false)
    private var lastFocus: MapFocus?
    private var sharing = false
    private var localTracking = false
    private var locateRequest = 0
    private var startedBatteryMonitoring = false
    private var tracking: MapTracking?
    private var routeLines: PolylineAnnotationManager?
    private var routeDots: CircleAnnotationManager?
    private var vehicle: PointAnnotationManager?
    private var vehicleImage: UIImage?
    private var drawnRoute: MapRoute?
    private var needsRouteCamera = false
    private var wasFollowingRoute = false
    private var pointSelection: MapPointSelection?
    private var pointSelectionCamera: AnyCancelable?
    private var pointSelectionTap: AnyCancelable?

    func applyTracking(_ tracking: MapTracking) {
        if self.tracking?.viewport !== tracking.viewport {
            if self.tracking?.viewport != nil { finishLocationRequest() }
            locateRequest = 0
            lastFocus = nil
        }
        self.tracking = tracking

        if tracking.routePreview, let map = viewIfLoaded as? MapView {
            let guiding = tracking.route?.guiding == true
            let panelHeight = CGFloat(tracking.route?.panelHeightDp ?? 0)
            let bottomMargin: CGFloat = tracking.pointSelection != nil ? CGFloat(tracking.bottomInsetDp) : max(guiding ? 170 : 210, panelHeight + 24)
            map.ornaments.options.logo.margins = CGPoint(x: 8, y: bottomMargin)
            map.ornaments.options.attributionButton.position = guiding || tracking.pointSelection != nil ? .bottomLeading : .bottomTrailing
            map.ornaments.options.attributionButton.margins = CGPoint(x: tracking.pointSelection != nil ? 104 : (guiding ? 75 : 8), y: bottomMargin)
            drawPickupRoute(tracking.route, on: map)
            if pointSelection !== tracking.pointSelection {
                pointSelectionCamera?.cancel()
                pointSelectionCamera = nil
                pointSelectionTap?.cancel()
                pointSelectionTap = nil
                pointSelection = tracking.pointSelection
                if let selection = pointSelection {
                    map.mapboxMap.setCamera(to: CameraOptions(center: coordinate(selection.initial), zoom: selection.initialZoom, pitch: 0))
                    map.gestures.options.pitchEnabled = false
                    pointSelectionCamera = map.mapboxMap.onCameraChanged.observe { event in
                        let center = event.cameraState.center
                        selection.updateCenter(latitude: center.latitude, longitude: center.longitude, zoom: event.cameraState.zoom)
                    }
                    pointSelectionTap = map.gestures.onMapTap.observe { [weak map] event in
                        map?.mapboxMap.setCamera(to: CameraOptions(center: event.coordinate))
                    }
                }
            }
        }
        guard !tracking.routePreview else { return }
        if let map = view as? MapView {
            let inset = CGFloat(tracking.bottomInsetDp)
            map.ornaments.options.logo.margins = CGPoint(x: 12, y: inset + 12)
            map.ornaments.options.attributionButton.position = .bottomLeading
            map.ornaments.options.attributionButton.margins = CGPoint(x: 104, y: inset + 10)
            applyPartner(tracking.partner, map: map)
            updateMapFocus(on: map)
        }
        if !tracking.hasLocalFix && tracking.viewport?.fix == nil {
            marker?.remove()
            marker = nil
        }
        if sharing && !tracking.sharing && !localTracking { finishLocationRequest() }
        // A pre-consent fix must not be sent. Ask Core Location for a new observation.
        if !sharing && tracking.sharing && locationRequest == .tracking {
            locationManager.stopUpdatingLocation()
            locationRequest = .idle
        }
        sharing = tracking.sharing
        if !sharing { stopBatteryMonitoring() }
        if isActive && !isDemo && locateRequest != Int(tracking.locateRequest) {
            locateRequest = Int(tracking.locateRequest)
            if view is MapView { locateTapped() }
            else { showLocationMessage("Карта недоступна") }
        }
        startSharedTrackingIfNeeded()
    }

    private func vehiclePointer() -> UIImage {
        if let vehicleImage { return vehicleImage }
        let rgb = UInt32(accentHex, radix: 16) ?? 0x2352E5
        let image = UIGraphicsImageRenderer(size: CGSize(width: 40, height: 40)).image { _ in
            let arrow = UIBezierPath()
            arrow.move(to: CGPoint(x: 20, y: 4))
            arrow.addLine(to: CGPoint(x: 34, y: 34))
            arrow.addLine(to: CGPoint(x: 20, y: 28))
            arrow.addLine(to: CGPoint(x: 6, y: 34))
            arrow.close()
            arrow.lineJoinStyle = .round
            arrow.lineWidth = 7
            UIColor.white.setStroke()
            arrow.stroke()
            let ink = UIColor(red: CGFloat(rgb >> 16) / 255, green: CGFloat((rgb >> 8) & 255) / 255,
                              blue: CGFloat(rgb & 255) / 255, alpha: 1)
            ink.setFill()
            arrow.fill()
            ink.setStroke()
            arrow.lineWidth = 1.5
            arrow.stroke()
        }
        vehicleImage = image
        return image
    }

    private func drawPickupRoute(_ route: MapRoute?, on map: MapView) {
        guard let route, route != drawnRoute else { return }
        let previous = drawnRoute
        drawnRoute = route
        let rgb = UInt32(accentHex, radix: 16) ?? 0x2352E5
        let tint: CGFloat = isDark ? 0.42 : 0
        func channel(_ shift: UInt32) -> CGFloat {
            CGFloat((rgb >> shift) & 255) / 255 * (1 - tint) + tint
        }
        let color = StyleColor(UIColor(
            red: channel(16), green: channel(8), blue: channel(0),
            alpha: 1
        ))
        let edge = StyleColor(isDark ? UIColor(red: 0.09, green: 0.11, blue: 0.16, alpha: 1) : .white)
        if previous?.path != route.path {
            let lines = routeLines ?? map.annotations.makePolylineAnnotationManager(id: "pickup-line")
            routeLines = lines
            lines.lineEmissiveStrength = 1
            let path = route.path.map { coordinate($0) }
            if path.count >= 2 {
                var outline = PolylineAnnotation(lineCoordinates: path)
                outline.lineColor = edge
                outline.lineWidth = 9
                var main = PolylineAnnotation(lineCoordinates: path)
                main.lineColor = color
                main.lineWidth = 6
                lines.annotations = [outline, main]
            } else {
                lines.annotations = []
            }
        }
        let dots = routeDots ?? map.annotations.makeCircleAnnotationManager(id: "pickup-points")
        routeDots = dots
        dots.circleEmissiveStrength = 1
        var destination = CircleAnnotation(centerCoordinate: coordinate(route.destination))
        destination.circleRadius = 9
        destination.circleColor = color
        destination.circleStrokeColor = edge
        destination.circleStrokeWidth = 3
        var markers = [destination]
        if let location = route.origin, let heading = route.bearing?.doubleValue, route.guiding {
            let cars = vehicle ?? map.annotations.makePointAnnotationManager(id: "pickup-vehicle")
            if vehicle == nil {
                cars.iconAllowOverlap = true
                cars.iconIgnorePlacement = true
                cars.iconRotationAlignment = .map
                cars.iconPitchAlignment = .viewport
                cars.iconEmissiveStrength = 1
                vehicle = cars
            }
            var car = PointAnnotation(id: "driver", coordinate: coordinate(location))
            car.image = .init(image: vehiclePointer(), name: "vehicle-\(accentHex)")
            car.iconRotate = heading
            cars.annotations = [car]
        } else if let location = route.origin {
            vehicle?.annotations = []
            var origin = CircleAnnotation(centerCoordinate: coordinate(location))
            origin.circleRadius = 6
            origin.circleColor = color
            origin.circleStrokeColor = edge
            origin.circleStrokeWidth = 2.5
            markers.append(origin)
        }
        dots.annotations = markers
        let needsPreviewFit = !route.guiding && (previous?.path != route.path ||
            previous?.destination != route.destination || previous?.panelHeightDp != route.panelHeightDp)
        let needsFollow = route.following &&
            (previous?.following != true || previous?.origin != route.origin || previous?.bearing != route.bearing)
        if needsPreviewFit || needsFollow {
            needsRouteCamera = true
            updateRouteCamera(on: map)
        }
    }

    private func coordinate(_ point: RouteCoordinate) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)
    }

    private func updateRouteCamera(on map: MapView) {
        guard needsRouteCamera, let route = drawnRoute, map.bounds.height > 0 else { return }
        guard !route.guiding || route.following else {
            needsRouteCamera = false
            return
        }
        needsRouteCamera = false
        let padding = UIEdgeInsets(top: min(map.bounds.height * 0.18, 110), left: map.bounds.width * 0.09,
                                   bottom: min(map.bounds.height * 0.6, max(225, CGFloat(route.panelHeightDp) + 60)),
                                   right: map.bounds.width * 0.09)
        let camera: CameraOptions
        if route.following, let origin = route.origin {
            let followPadding = UIEdgeInsets(top: min(map.bounds.height * 0.21, 135),
                                             left: 0, bottom: min(map.bounds.height * 0.12, 100), right: 0)
            camera = CameraOptions(center: coordinate(origin), padding: followPadding,
                                   zoom: 16.4, bearing: route.bearing?.doubleValue ?? map.mapboxMap.cameraState.bearing,
                                   pitch: 35)
        } else if route.path.count >= 2 {
            camera = map.mapboxMap.camera(for: (route.path + [route.destination]).map { coordinate($0) },
                                          padding: padding, bearing: 0, pitch: 0)
        } else {
            camera = CameraOptions(center: coordinate(route.destination), padding: padding, zoom: 15)
        }
        if route.following && !UIAccessibility.isReduceMotionEnabled {
            map.camera.ease(to: camera, duration: wasFollowingRoute ? 0.7 : 0.5, curve: .linear)
        } else {
            map.mapboxMap.setCamera(to: camera)
        }
        wasFollowingRoute = route.following
    }

    func gestureManager(_ gestureManager: GestureManager, didBegin gestureType: GestureType) {
        guard gestureType != .singleTap else { return }
        tracking?.viewport?.explored()
        guard let route = drawnRoute, route.following else { return }
        needsRouteCamera = false
        wasFollowingRoute = false
        route.onExplore?()
    }

    func gestureManager(_ gestureManager: GestureManager, didEnd gestureType: GestureType, willAnimate: Bool) {}
    func gestureManager(_ gestureManager: GestureManager, didEndAnimatingFor gestureType: GestureType) {}

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        if let map = viewIfLoaded as? MapView {
            updateRouteCamera(on: map)
            updateMapFocus(on: map)
        }
    }

    private func startSharedTrackingIfNeeded() {
        guard sharing, isActive, !isDemo, UIApplication.shared.applicationState == .active else { return }
        let manager = locationManager
        guard manager.authorizationStatus == .authorizedWhenInUse || manager.authorizationStatus == .authorizedAlways else { return }
        if !startedBatteryMonitoring {
            MapBattery.begin()
            startedBatteryMonitoring = true
        }
        if locationRequest == .idle {
            locationRequest = .tracking
            manager.startUpdatingLocation()
        }
    }

    private func stopBatteryMonitoring() {
        if startedBatteryMonitoring {
            MapBattery.end()
            startedBatteryMonitoring = false
        }
    }

    private func updateMapFocus(on map: MapView) {
        guard isActive, !isDemo, let tracking, let focus = tracking.focus, focus !== lastFocus,
              map.bounds.height > 0, map.bounds.width > 0 else { return }
        lastFocus = focus
        let height = map.bounds.height
        let padding = UIEdgeInsets(top: min(height * 0.28, map.safeAreaInsets.top + 130), left: 64,
                                   bottom: min(height * 0.46, CGFloat(tracking.bottomInsetDp) + map.safeAreaInsets.bottom + 86),
                                   right: 64)
        var target = CameraOptions(center: coordinate(focus.center), padding: padding,
                                   zoom: max(map.mapboxMap.cameraState.zoom, 15), bearing: 0, pitch: 0)
        if let other = focus.other, let fitted = try? map.mapboxMap.camera(
            for: [coordinate(focus.center), coordinate(other)],
            camera: CameraOptions(padding: padding, bearing: 0, pitch: 0),
            coordinatesPadding: .zero, maxZoom: 16, offset: nil
        ) {
            target = fitted
        }
        if UIAccessibility.isReduceMotionEnabled || !map.mapboxMap.isStyleLoaded {
            map.mapboxMap.setCamera(to: target)
        } else if focus.trackingMove {
            map.camera.ease(to: target, duration: 0.9, curve: .easeInOut)
        } else {
            map.camera.fly(to: target, duration: 0.75)
        }
    }

    private func applyPartner(_ point: PartnerMapPoint?, map: MapView) {
        guard isActive, !isDemo, let point else {
            partnerMarker?.remove()
            partnerMarker = nil
            return
        }
        partnerPin.onTap = { [weak self] in self?.tracking?.viewport?.showPartnerInfo() }
        partnerPin.apply(name: point.name, avatarURL: point.avatarUrl, pink: accentHex == "E52352",
                         dark: isDark, details: point.details)
        let coordinate = CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)
        if let partnerMarker {
            partnerMarker.annotatedFeature = .geometry(Point(coordinate))
        } else {
            let annotation = ViewAnnotation(coordinate: coordinate, view: partnerPin)
            annotation.allowOverlap = true
            annotation.variableAnchors = [ViewAnnotationAnchorConfig(anchor: .bottom, offsetY: -6)]
            map.viewAnnotations.add(annotation)
            partnerMarker = annotation
        }
    }

    func applyProfile(name: String, avatarURL: String?) {
        ownPin.apply(name: name, avatarURL: avatarURL, pink: accentHex == "E52352", dark: isDark,
                     details: tracking?.ownDetails)
    }

    private lazy var locationManager: CLLocationManager = {
        let manager = CLLocationManager()
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.delegate = self
        return manager
    }()
    private var locationRequest = LocationRequest.idle
    private var fixTimeout: Timer?
    private var fixRetry: Timer?

    override func loadView() {
        guard
            let rawToken = Bundle.main.object(forInfoDictionaryKey: "MBXAccessToken") as? String,
            rawToken.hasPrefix("pk.")
        else {
            let placeholder = UILabel()
            placeholder.overrideUserInterfaceStyle = isDark ? .dark : .light
            placeholder.backgroundColor = .systemBackground
            placeholder.textColor = .secondaryLabel
            placeholder.text = "Карта недоступна: нужен публичный токен Mapbox"
            placeholder.textAlignment = .center
            placeholder.numberOfLines = 0
            view = placeholder
            applyVisibility(to: placeholder)
            return
        }

        MapboxOptions.accessToken = rawToken
        let mapSettings = SettingsServiceFactory.getInstance(storageType: .persistent)
        _ = mapSettings.set(key: MapboxCommonSettings.language, value: "ru")
        let camera = CameraOptions(
            center: CLLocationCoordinate2D(latitude: 45.03547, longitude: 38.975313),
            zoom: 12.5
        )
        let map = MapView(frame: .zero, mapInitOptions: MapInitOptions(mapStyle: mapStyle, cameraOptions: camera))
        map.overrideUserInterfaceStyle = isDark ? .dark : .light
        map.gestures.delegate = self
        // The dashboard replaces this initial safe-area offset once Compose measures it.
        let ornamentMargins = CGPoint(x: 8, y: 90)
        map.ornaments.options.logo.position = .bottomLeading
        map.ornaments.options.logo.margins = ornamentMargins
        map.ornaments.options.attributionButton.position = .bottomTrailing
        map.ornaments.options.attributionButton.margins = ornamentMargins
        map.ornaments.options.scaleBar.visibility = .hidden
        map.ornaments.options.compass.visibility = .hidden
        view = map
        applyVisibility(to: map)
    }

    private var mapStyle: MapStyle {
        MapStyle(json: MapDefaultsKt.togetherMapStyleJson(dark: isDark))
    }

    func apply(mode: String, visibility: String, accentHex: String) {
        let active = visibility != "hidden"
        let demo = visibility == "demo"
        if isActive != active || isDemo != demo {
            isActive = active
            isDemo = demo
            if !active || demo {
                finishLocationRequest()
            }
            if let loadedView = viewIfLoaded { applyVisibility(to: loadedView) }
        }

        let dark = mode == "dark"
        let modeChanged = isDark != dark
        let accentChanged = self.accentHex != accentHex
        guard modeChanged || accentChanged else { return }
        isDark = dark
        self.accentHex = accentHex
        vehicleImage = nil
        drawnRoute = nil
        if modeChanged {
            viewIfLoaded?.overrideUserInterfaceStyle = dark ? .dark : .light
        }
        guard let map = viewIfLoaded as? MapView else { return }
        if modeChanged {
            // The URI stays the same, so the SDK applies the incremental style configuration.
            map.mapboxMap.mapStyle = mapStyle
        }
    }

    private func applyVisibility(to view: UIView) {
        // Keep the MapView attached so tab switches do not recreate or reset its camera.
        view.isHidden = !isActive
        view.isUserInteractionEnabled = isActive
        view.accessibilityElementsHidden = !isActive
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        finishLocationRequest()
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        let notifications = NotificationCenter.default
        notifications.addObserver(self, selector: #selector(resumed), name: UIApplication.didBecomeActiveNotification, object: nil)
        notifications.addObserver(self, selector: #selector(paused), name: UIApplication.didEnterBackgroundNotification, object: nil)
    }

    @objc private func resumed() {
        guard isActive, !isDemo else { return }
        if locationRequest == .permission || locationRequest == .fix {
            // Permission sheets and other system overlays briefly make the app inactive.
            // A fix delivered during that interval may be the only one on a stationary phone.
            locationManagerDidChangeAuthorization(locationManager)
        }
        startSharedTrackingIfNeeded()
    }

    @objc private func paused() {
        finishLocationRequest()
    }

    private func locateTapped() {
        guard isActive, !isDemo, locationRequest == .idle || locationRequest == .tracking else { return }
        let manager = locationManager
        switch manager.authorizationStatus {
        case .notDetermined:
            locationRequest = .permission
            manager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse, .authorizedAlways:
            requestFix(using: manager)
        case .denied, .restricted:
            showLocationMessage("Разреши доступ к геопозиции в настройках iOS.")
        @unknown default:
            showLocationMessage("Доступ к геопозиции недоступен.")
        }
    }

    private func requestFix(using manager: CLLocationManager) {
        guard isActive, !isDemo else { return }
        guard UIApplication.shared.applicationState == .active else {
            if locationRequest == .idle { locationRequest = .permission }
            return
        }
        localTracking = true
        if locationRequest == .tracking || locationRequest == .fix { manager.stopUpdatingLocation() }
        locationRequest = .fix
        cancelFixTimers()
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.startUpdatingLocation()
        if !sharing, let cached = manager.location, Self.isFresh(cached) {
            locationManager(manager, didUpdateLocations: [cached])
            return
        }
        // Restart the service for a new initial fix even if the device has not moved.
        fixRetry = Timer.scheduledTimer(withTimeInterval: 10, repeats: false) { [weak self] _ in
            guard let self, self.locationRequest == .fix,
                  UIApplication.shared.applicationState == .active else { return }
            manager.stopUpdatingLocation()
            manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
            manager.startUpdatingLocation()
        }
        fixTimeout = Timer.scheduledTimer(withTimeInterval: 25, repeats: false) { [weak self] _ in
            guard let self, self.locationRequest == .fix,
                  UIApplication.shared.applicationState == .active else { return }
            let reduced = manager.accuracyAuthorization == .reducedAccuracy
            self.finishLocationRequest()
            self.showLocationMessage(reduced
                ? "Нет свежей точки. В настройках iOS открой Together → Геопозиция и включи «Точная геопозиция»."
                : "iPhone не получил свежие координаты. Проверь связь и попробуй ещё раз у окна или на улице.")
        }
    }

    private func cancelFixTimers() {
        fixRetry?.invalidate()
        fixRetry = nil
        fixTimeout?.invalidate()
        fixTimeout = nil
    }

    private func finishLocationRequest() {
        if locationRequest == .fix || locationRequest == .tracking {
            locationManager.stopUpdatingLocation()
        }
        locationRequest = .idle
        localTracking = false
        tracking?.viewport?.resetLocation()
        marker?.remove()
        marker = nil
        stopBatteryMonitoring()
        cancelFixTimers()
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        switch manager.authorizationStatus {
        case .authorizedWhenInUse, .authorizedAlways:
            if locationRequest == .permission || locationRequest == .fix {
                requestFix(using: manager)
            }
            startSharedTrackingIfNeeded()
        case .denied, .restricted:
            if locationRequest != .idle {
                finishLocationRequest()
                showLocationMessage("Разреши доступ к геопозиции в настройках iOS.")
            }
        case .notDetermined:
            break
        @unknown default:
            if locationRequest != .idle {
                finishLocationRequest()
            }
        }
    }

    private static func isFresh(_ fix: CLLocation) -> Bool {
        fix.horizontalAccuracy >= 0 && (-30...5).contains(fix.timestamp.timeIntervalSinceNow)
            && CLLocationCoordinate2DIsValid(fix.coordinate)
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard isActive, !isDemo, UIApplication.shared.applicationState == .active,
              locationRequest == .fix || locationRequest == .tracking else { return }
        guard
            let map = viewIfLoaded as? MapView,
            let fix = locations.last(where: Self.isFresh)
        else {
            return
        }
        cancelFixTimers()
        manager.desiredAccuracy = kCLLocationAccuracyBest
        locationRequest = .tracking
        if let marker {
            marker.annotatedFeature = .geometry(Point(fix.coordinate))
        } else {
            let annotation = ViewAnnotation(coordinate: fix.coordinate, view: ownPin)
            annotation.allowOverlap = true
            annotation.variableAnchors = [ViewAnnotationAnchorConfig(anchor: .top, offsetY: 6)]
            map.viewAnnotations.add(annotation)
            marker = annotation
        }
        tracking?.publish(sample: MapLocationSample(
            latitude: fix.coordinate.latitude, longitude: fix.coordinate.longitude,
            accuracyMeters: fix.horizontalAccuracy, capturedAtMillis: Int64(fix.timestamp.timeIntervalSince1970 * 1000),
            speedMetersPerSecond: fix.speed, batteryPercent: sharing ? MapBattery.percent : -1
        ))
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        guard locationRequest == .fix else { return }
        let code = (error as? CLError)?.code
        if code == .locationUnknown || (code == .network && fixRetry?.isValid == true) { return }
        finishLocationRequest()
        switch code {
        case .denied: showLocationMessage("Проверь службы геолокации и доступ Together в настройках iOS.")
        case .network: showLocationMessage("iPhone не смог получить геопозицию по сети. Проверь подключение.")
        default: showLocationMessage("Не удалось определить местоположение. Попробуй ещё раз.")
        }
    }

    private func showLocationMessage(_ message: String) {
        tracking?.viewport?.unavailable(message: message)
    }
}

private enum TogetherSession {
    static let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "app.together.mobile",
        kSecAttrAccount as String: "together-session"
    ]

    static func read() -> String? {
        var attributes = query
        attributes[kSecReturnData as String] = true
        attributes[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        guard SecItemCopyMatching(attributes as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    static func write(_ token: String?) {
        guard let token else {
            SecItemDelete(query as CFDictionary)
            return
        }
        let value = [kSecValueData as String: Data(token.utf8)]
        if SecItemUpdate(query as CFDictionary, value as CFDictionary) == errSecItemNotFound {
            var attributes = query
            attributes[kSecValueData as String] = Data(token.utf8)
            attributes[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            SecItemAdd(attributes as CFDictionary, nil)
        }
    }
}

private enum TelegramSignIn {
    static let universalLinks = Bundle.main.object(forInfoDictionaryKey: "TogetherTelegramLinks") as? String == "YES"
    static let client = IosTelegram(universalLinks: universalLinks)

    static func receive(_ url: URL) {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.user == nil, parts.password == nil, parts.port == nil, parts.fragment == nil else { return }
        if universalLinks {
            guard parts.scheme == "https", parts.host == "app912596079-login.tg.dev",
                  ["", "/", "/tglogin"].contains(parts.percentEncodedPath) else { return }
        } else {
            guard parts.scheme == "com.khudob1n.together", parts.host == "tglogin",
                  parts.percentEncodedPath.isEmpty else { return }
        }
        let items = parts.queryItems ?? []
        let codes = items.filter { $0.name == "code" }
        if items.contains(where: { $0.name == "error" }) {
            client.receive(code: nil)
        } else if codes.count == 1, let code = codes.first?.value, (1...2048).contains(code.utf8.count) {
            client.receive(code: code)
        }
    }
}

struct TogetherScreen: UIViewControllerRepresentable {
    let initialAppearance: String
    let onAppearanceChanged: (String) -> Void

    func makeUIViewController(context: Context) -> UIViewController {
        let chatMedia = TogetherChatMedia()
        let controller = MainViewControllerKt.MainViewController(
            initialAppearance: initialAppearance,
            onAppearanceChanged: onAppearanceChanged,
            mapViewControllerFactory: { TogetherMapViewController(mode: $0, visibility: $1, accentHex: $2) },
            updateMapState: { controller, mode, visibility, accentHex, name, avatarURL, tracking in
                guard let map = controller as? TogetherMapViewController else { return }
                map.apply(mode: mode, visibility: visibility, accentHex: accentHex)
                map.applyProfile(name: name, avatarURL: avatarURL)
                map.applyTracking(tracking)
            },
            readSession: TogetherSession.read,
            writeSession: TogetherSession.write,
            telegram: TelegramSignIn.client,
            backgroundLocation: TogetherBackgroundLocation(),
            chatMedia: chatMedia,
            createPickupNavigation: { TogetherPickupNavigation() }
        )
        chatMedia.host = controller
        return controller
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {
        let style: UIUserInterfaceStyle = initialAppearance.hasSuffix("-dark") ? .dark : .light
        if let window = controller.viewIfLoaded?.window, window.overrideUserInterfaceStyle != style {
            window.overrideUserInterfaceStyle = style
            window.rootViewController?.setNeedsStatusBarAppearanceUpdate()
        }
    }
}

private final class TogetherNotificationDelegate: NSObject, UNUserNotificationCenterDelegate {
    static let shared = TogetherNotificationDelegate()

    func userNotificationCenter(
        _ center: UNUserNotificationCenter, willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        return [.banner, .list, .sound]
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse
    ) async {
        if response.notification.request.identifier.hasPrefix("together-task:") {
            await MainActor.run { IosTaskNotificationsKt.openTaskRemindersTab() }
        }
    }
}

private struct TogetherRoot: View {
    @AppStorage("together.appearance") private var appearance = "blue-light"

    var body: some View {
        TogetherScreen(
            initialAppearance: appearance,
            onAppearanceChanged: { appearance = $0 }
        )
        .ignoresSafeArea()
        .onOpenURL { url in
            if url.scheme == "together" {
                InvitationLinksKt.receiveTogetherLink(url: url.absoluteString)
            } else {
                TelegramSignIn.receive(url)
            }
        }
        .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
            if let url = activity.webpageURL { TelegramSignIn.receive(url) }
        }
        .preferredColorScheme(appearance.hasSuffix("-dark") ? .dark : .light)
    }
}

@main
struct TogetherApp: App {
    init() {
        UNUserNotificationCenter.current().delegate = TogetherNotificationDelegate.shared
    }

    var body: some Scene {
        WindowGroup { TogetherRoot() }
    }
}
