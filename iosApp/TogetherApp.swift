import Combine
import CoreLocation
import MapboxCommon
import MapboxMaps
import Security
import SwiftUI
import TogetherKit
import UIKit
import UserNotifications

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
    private let partnerLabel = UILabel()
    private var lastPartnerFocus = 0
    private var sharing = false
    private var permissionRequest = 0
    private var startedBatteryMonitoring = false
    private var ownDetails: MapPointDetails?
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
        self.tracking = tracking
        locateButton?.isHidden = isDemo || tracking.routePreview
        if tracking.routePreview, let map = viewIfLoaded as? MapView {
            let guiding = tracking.route?.guiding == true
            let panelHeight = CGFloat(tracking.route?.panelHeightDp ?? 0)
            let bottomMargin: CGFloat = tracking.pointSelection != nil ? 90 : max(guiding ? 170 : 210, panelHeight + 24)
            map.ornaments.options.logo.margins = CGPoint(x: 8, y: bottomMargin)
            map.ornaments.options.attributionButton.position = guiding ? .bottomLeading : .bottomTrailing
            map.ornaments.options.attributionButton.margins = CGPoint(x: guiding ? 75 : 8, y: bottomMargin)
            drawPickupRoute(tracking.route, on: map)
            if pointSelection !== tracking.pointSelection {
                pointSelectionCamera?.cancel()
                pointSelectionCamera = nil
                pointSelectionTap?.cancel()
                pointSelectionTap = nil
                pointSelection = tracking.pointSelection
                if let selection = pointSelection {
                    map.mapboxMap.setCamera(to: CameraOptions(center: coordinate(selection.initial), zoom: 15))
                    pointSelectionCamera = map.mapboxMap.onCameraChanged.observe { event in
                        let center = event.cameraState.center
                        selection.updateCenter(latitude: center.latitude, longitude: center.longitude)
                    }
                    pointSelectionTap = map.gestures.onMapTap.observe { [weak map] event in
                        map?.mapboxMap.setCamera(to: CameraOptions(center: event.coordinate))
                    }
                }
            }
        }
        ownDetails = tracking.ownDetails
        updateMarkerDetails()
        sharing = tracking.sharing
        if !sharing { stopBatteryMonitoring() }
        let request = Int(tracking.permissionRequest)
        if request != permissionRequest {
            permissionRequest = request
            if sharing && isActive && !isDemo && locationRequest == .idle {
                if locationManager.authorizationStatus == .notDetermined {
                    locationRequest = .permission
                    locationManager.requestWhenInUseAuthorization()
                } else if locationManager.authorizationStatus == .denied || locationManager.authorizationStatus == .restricted {
                    showLocationMessage("Разреши доступ к геопозиции в настройках iOS.")
                }
            }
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
        guard gestureType != .singleTap, let route = drawnRoute, route.following else { return }
        needsRouteCamera = false
        wasFollowingRoute = false
        route.onExplore?()
    }

    func gestureManager(_ gestureManager: GestureManager, didEnd gestureType: GestureType, willAnimate: Bool) {}
    func gestureManager(_ gestureManager: GestureManager, didEndAnimatingFor gestureType: GestureType) {}

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        if let map = viewIfLoaded as? MapView { updateRouteCamera(on: map) }
    }

    private func startSharedTrackingIfNeeded() {
        guard sharing, isActive, !isDemo, UIApplication.shared.applicationState == .active else { return }
        let manager = locationManager
        guard manager.authorizationStatus == .authorizedWhenInUse || manager.authorizationStatus == .authorizedAlways else { return }
        if !UIDevice.current.isBatteryMonitoringEnabled {
            UIDevice.current.isBatteryMonitoringEnabled = true
            startedBatteryMonitoring = true
        }
        if locationRequest == .idle {
            locationRequest = .tracking
            manager.startUpdatingLocation()
        }
    }

    private func stopBatteryMonitoring() {
        if startedBatteryMonitoring {
            UIDevice.current.isBatteryMonitoringEnabled = false
            startedBatteryMonitoring = false
        }
    }

    func applyPartner(_ point: PartnerMapPoint?, focusRequest: Int) {
        let shouldFocus = focusRequest != lastPartnerFocus
        lastPartnerFocus = focusRequest
        guard isActive, !isDemo, let point, let map = view as? MapView else {
            partnerMarker?.remove()
            partnerMarker = nil
            return
        }
        let coordinate = CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)
        let lines = [point.name, point.details.activity, point.details.lowBattery].compactMap { $0 }
        let labelText = NSMutableAttributedString(string: lines.joined(separator: "\n"))
        if let battery = point.details.lowBattery, let range = labelText.string.range(of: battery, options: .backwards) {
            labelText.addAttribute(.foregroundColor, value: UIColor.systemRed, range: NSRange(range, in: labelText.string))
        }
        partnerLabel.attributedText = labelText
        partnerLabel.accessibilityLabel = "Метка партнёра: " + lines.joined(separator: ", ")
        if let partnerMarker {
            partnerMarker.annotatedFeature = .geometry(Point(coordinate))
        } else {
            partnerLabel.frame = CGRect(x: 0, y: 0, width: 124, height: 62)
            partnerLabel.font = .preferredFont(forTextStyle: .caption1)
            partnerLabel.textAlignment = .center
            partnerLabel.numberOfLines = 3
            partnerLabel.textColor = .label
            partnerLabel.backgroundColor = .secondarySystemBackground
            partnerLabel.layer.cornerRadius = 12
            partnerLabel.clipsToBounds = true
            let annotation = ViewAnnotation(coordinate: coordinate, view: partnerLabel)
            annotation.allowOverlap = true
            annotation.variableAnchors = [ViewAnnotationAnchorConfig(anchor: .bottom, offsetY: 28)]
            map.viewAnnotations.add(annotation)
            partnerMarker = annotation
        }
        if shouldFocus {
            let target = CameraOptions(center: coordinate, zoom: max(map.mapboxMap.cameraState.zoom, 15))
            if UIAccessibility.isReduceMotionEnabled { map.mapboxMap.setCamera(to: target) }
            else { map.camera.fly(to: target, duration: 0.95) }
        }
    }
    private var markerName = "Я"
    private var photoURL: String?
    private var photoTask: URLSessionDataTask?
    private let markerAvatar = UIImageView(frame: CGRect(x: 40, y: 0, width: 44, height: 44))
    private let markerInitial = UILabel(frame: CGRect(x: 40, y: 0, width: 44, height: 44))
    private let markerTime = UILabel(frame: CGRect(x: 0, y: 47, width: 124, height: 20))
    private let markerBattery = UILabel(frame: CGRect(x: 0, y: 70, width: 124, height: 20))

    func applyProfile(name: String, avatarURL: String?) {
        markerName = name
        updateMarkerDetails()
        markerInitial.text = name.first.map { String($0).uppercased() } ?? "Я"
        guard photoURL != avatarURL else { return }
        photoURL = avatarURL
        photoTask?.cancel()
        markerAvatar.image = nil
        markerInitial.isHidden = false
        guard let avatarURL, let url = URL(string: avatarURL), url.scheme == "https" else { return }
        photoTask = URLSession.shared.dataTask(with: url) { [weak self] data, _, _ in
            guard let data, let image = UIImage(data: data) else { return }
            DispatchQueue.main.async {
                guard let self, self.photoURL == avatarURL else { return }
                self.markerAvatar.image = image
                self.markerInitial.isHidden = true
            }
        }
        photoTask?.resume()
    }
    private lazy var locationManager: CLLocationManager = {
        let manager = CLLocationManager()
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.delegate = self
        return manager
    }()
    private var locationRequest = LocationRequest.idle
    private var fixTimeout: Timer?
    private weak var locateButton: UIButton?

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
        // Mapbox adds these margins to the safe area; the tab bar occupies 82 points.
        let ornamentMargins = CGPoint(x: 8, y: 90)
        map.ornaments.options.logo.position = .bottomLeading
        map.ornaments.options.logo.margins = ornamentMargins
        map.ornaments.options.attributionButton.position = .bottomTrailing
        map.ornaments.options.attributionButton.margins = ornamentMargins
        map.ornaments.options.scaleBar.visibility = .hidden
        map.ornaments.options.compass.visibility = .hidden
        view = map
        addLocateButton(to: map)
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
            locateButton?.layer.borderColor = UIColor.separator.resolvedColor(with: map.traitCollection).cgColor
        }
        locateButton?.setImage(locatePointerImage(), for: .normal)
    }

    private func applyVisibility(to view: UIView) {
        // Keep the MapView attached so tab switches do not recreate or reset its camera.
        locateButton?.isHidden = isDemo || tracking?.routePreview == true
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
        notifications.addObserver(self, selector: #selector(paused), name: UIApplication.willResignActiveNotification, object: nil)
    }

    @objc private func resumed() {
        if locationRequest == .permission,
           locationManager.authorizationStatus == .authorizedWhenInUse || locationManager.authorizationStatus == .authorizedAlways {
            requestFix(using: locationManager)
        }
        startSharedTrackingIfNeeded()
    }

    @objc private func paused() {
        stopBatteryMonitoring()
        if locationRequest != .permission { finishLocationRequest() }
    }

    private func addLocateButton(to map: MapView) {
        let button = UIButton(type: .system)
        button.translatesAutoresizingMaskIntoConstraints = false
        button.setImage(locatePointerImage(), for: .normal)
        button.backgroundColor = .systemBackground
        button.layer.cornerRadius = 18
        button.layer.cornerCurve = .continuous
        button.layer.borderWidth = 1
        button.layer.borderColor = UIColor.separator.resolvedColor(with: map.traitCollection).cgColor
        button.accessibilityLabel = "Моё местоположение"
        button.addTarget(self, action: #selector(locateTapped), for: .touchUpInside)
        map.addSubview(button)
        NSLayoutConstraint.activate([
            button.trailingAnchor.constraint(equalTo: map.safeAreaLayoutGuide.trailingAnchor, constant: -16),
            button.bottomAnchor.constraint(equalTo: map.safeAreaLayoutGuide.bottomAnchor, constant: -144),
            button.widthAnchor.constraint(equalToConstant: 48),
            button.heightAnchor.constraint(equalToConstant: 48),
        ])
        locateButton = button
    }

    private func locatePointerImage() -> UIImage {
        let rgb = UInt32(accentHex, radix: 16) ?? 0x2352E5
        let red = CGFloat((rgb >> 16) & 0xFF) / 255
        let green = CGFloat((rgb >> 8) & 0xFF) / 255
        let blue = CGFloat(rgb & 0xFF) / 255

        func tone(_ neutral: CGFloat, _ amount: CGFloat) -> CGColor {
            UIColor(
                red: red + (neutral - red) * amount,
                green: green + (neutral - green) * amount,
                blue: blue + (neutral - blue) * amount,
                alpha: 1
            ).cgColor
        }

        let colors = [
            tone(1, 0.67),
            tone(1, isDark ? 0.30 : 0.10),
            tone(0, isDark ? 0.04 : 0.25),
        ]

        // Match the tab bar's tonal highlights without relying on a system glyph.
        return UIGraphicsImageRenderer(size: CGSize(width: 26, height: 26)).image { output in
            let context = output.cgContext
            context.scaleBy(x: 26.0 / 24.0, y: 26.0 / 24.0)
            let pointer = UIBezierPath()
            pointer.move(to: CGPoint(x: 19.1, y: 3.1))
            pointer.addCurve(to: CGPoint(x: 20.9, y: 4.9),
                             controlPoint1: CGPoint(x: 20.3, y: 2.6), controlPoint2: CGPoint(x: 21.4, y: 3.7))
            pointer.addLine(to: CGPoint(x: 14.5, y: 20.1))
            pointer.addCurve(to: CGPoint(x: 11.9, y: 20.0),
                             controlPoint1: CGPoint(x: 14.0, y: 21.3), controlPoint2: CGPoint(x: 12.3, y: 21.2))
            pointer.addLine(to: CGPoint(x: 9.8, y: 14.2))
            pointer.addLine(to: CGPoint(x: 4.0, y: 12.1))
            pointer.addCurve(to: CGPoint(x: 3.9, y: 9.5),
                             controlPoint1: CGPoint(x: 2.8, y: 11.7), controlPoint2: CGPoint(x: 2.7, y: 10.0))
            pointer.close()

            guard let gradient = CGGradient(
                colorsSpace: CGColorSpaceCreateDeviceRGB(),
                colors: colors as CFArray,
                locations: [0, 0.50, 1]
            ) else { return }
            context.saveGState()
            pointer.addClip()
            context.drawLinearGradient(
                gradient, start: CGPoint(x: 3, y: 4), end: CGPoint(x: 19, y: 23),
                options: [.drawsBeforeStartLocation, .drawsAfterEndLocation]
            )
            context.restoreGState()

            // The dark rim keeps the brightest highlight legible on a light button.
            if !isDark {
                context.setStrokeColor(tone(0, 0.25))
                pointer.lineWidth = 0.75
                pointer.stroke()
            }
        }.withRenderingMode(.alwaysOriginal)
    }

    @objc private func locateTapped() {
        guard isActive, !isDemo, locationRequest == .idle || locationRequest == .tracking else { return }
        let manager = locationManager
        switch manager.authorizationStatus {
        case .notDetermined:
            locationRequest = .permission
            locateButton?.isEnabled = false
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
        locationRequest = .fix
        locateButton?.isEnabled = false
        fixTimeout?.invalidate()
        fixTimeout = Timer.scheduledTimer(withTimeInterval: 12, repeats: false) { [weak self] _ in
            guard let self, self.locationRequest == .fix else { return }
            self.finishLocationRequest()
            self.showLocationMessage("Не удалось определить местоположение. Попробуй ещё раз.")
        }
        manager.startUpdatingLocation()
    }

    private func finishLocationRequest() {
        if locationRequest == .fix || locationRequest == .tracking {
            locationManager.stopUpdatingLocation()
        }
        locationRequest = .idle
        marker?.remove()
        marker = nil
        stopBatteryMonitoring()
        fixTimeout?.invalidate()
        fixTimeout = nil
        locateButton?.isEnabled = true
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        switch manager.authorizationStatus {
        case .authorizedWhenInUse, .authorizedAlways:
            if locationRequest == .permission {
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

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard isActive, !isDemo, UIApplication.shared.applicationState == .active,
              locationRequest == .fix || locationRequest == .tracking else { return }
        let recenter = locationRequest == .fix
        guard
            let map = viewIfLoaded as? MapView,
            let fix = locations.last(where: {
                $0.horizontalAccuracy >= 0 &&
                    abs($0.timestamp.timeIntervalSinceNow) <= 30 &&
                    CLLocationCoordinate2DIsValid($0.coordinate)
            })
        else {
            return
        }
        fixTimeout?.invalidate()
        fixTimeout = nil
        locateButton?.isEnabled = true
        locationRequest = .tracking
        updateMarker(on: map, fix: fix)
        if sharing {
            let level = UIDevice.current.batteryLevel
            tracking?.publish(sample: MapLocationSample(
                latitude: fix.coordinate.latitude,
                longitude: fix.coordinate.longitude,
                accuracyMeters: fix.horizontalAccuracy,
                capturedAtMillis: Int64(fix.timestamp.timeIntervalSince1970 * 1000),
                speedMetersPerSecond: fix.speed,
                batteryPercent: level >= 0 ? Int32((level * 100).rounded()) : -1
            ))
        }
        guard recenter else { return }
        let target = CameraOptions(
            center: fix.coordinate,
            zoom: max(map.mapboxMap.cameraState.zoom, 15)
        )
        if UIAccessibility.isReduceMotionEnabled {
            map.mapboxMap.setCamera(to: target)
        } else {
            map.camera.fly(to: target, duration: 1.15)
        }
    }

    private func updateMarker(on map: MapView, fix: CLLocation) {
        if let marker {
            marker.annotatedFeature = .geometry(Point(fix.coordinate))
        } else {
            let view = UIView(frame: CGRect(x: 0, y: 0, width: 124, height: 90))
            view.isUserInteractionEnabled = false
            markerInitial.text = markerName.first.map { String($0).uppercased() } ?? "Я"
            markerInitial.font = .preferredFont(forTextStyle: .headline)
            markerInitial.textAlignment = .center
            markerInitial.backgroundColor = .secondarySystemBackground
            markerInitial.layer.cornerRadius = 14
            markerInitial.layer.cornerCurve = .continuous
            markerInitial.clipsToBounds = true
            markerAvatar.contentMode = .scaleAspectFill
            markerAvatar.layer.cornerRadius = 14
            markerAvatar.layer.cornerCurve = .continuous
            markerAvatar.clipsToBounds = true
            markerTime.font = .preferredFont(forTextStyle: .caption2)
            markerTime.textAlignment = .center
            markerTime.backgroundColor = .secondarySystemBackground
            markerTime.layer.cornerRadius = 9
            markerTime.clipsToBounds = true
            markerBattery.font = .preferredFont(forTextStyle: .caption2)
            markerBattery.textAlignment = .center
            markerBattery.textColor = .systemRed
            markerBattery.backgroundColor = .secondarySystemBackground
            markerBattery.layer.cornerRadius = 9
            markerBattery.clipsToBounds = true
            view.addSubview(markerInitial)
            view.addSubview(markerAvatar)
            view.addSubview(markerTime)
            view.addSubview(markerBattery)
            let annotation = ViewAnnotation(coordinate: fix.coordinate, view: view)
            annotation.allowOverlap = true
            map.viewAnnotations.add(annotation)
            marker = annotation
        }
        updateMarkerDetails()
    }

    private func updateMarkerDetails() {
        markerTime.text = ownDetails?.activity ?? markerName
        markerBattery.text = ownDetails?.lowBattery
        markerBattery.isHidden = ownDetails?.lowBattery == nil
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        guard locationRequest == .fix else { return }
        finishLocationRequest()
        let denied = (error as? CLError)?.code == .denied
        showLocationMessage(denied
            ? "Проверь разрешение на геопозицию в настройках iOS."
            : "Не удалось определить местоположение. Попробуй ещё раз.")
    }

    private func showLocationMessage(_ message: String) {
        guard isActive, viewIfLoaded?.window != nil, presentedViewController == nil else { return }
        let alert = UIAlertController(title: "Моё местоположение", message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "Понятно", style: .default))
        present(alert, animated: true)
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
                map.applyPartner(tracking.partner, focusRequest: Int(tracking.focusRequest))
                map.applyTracking(tracking)
            },
            readSession: TogetherSession.read,
            writeSession: TogetherSession.write,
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
        .onOpenURL { InvitationLinksKt.receiveTogetherLink(url: $0.absoluteString) }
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
