import Combine
import CoreLocation
import Foundation
import MapboxDirections
import MapboxNavigationCore
import TogetherKit
import UIKit

final class TogetherPickupNavigation: NSObject, PickupNavigation {
    private static let locale = Locale(identifier: "ru_RU")
    private static let mutePreference = "together.pickupVoiceMuted"
    private static let provider = MapboxNavigationProvider(coreConfig: CoreConfig(locale: locale, predictiveCacheConfig: nil))

    private var request: Task<NavigationRoutes, Error>?
    private var requestGeneration = 0
    private var previewRoutes: NavigationRoutes?
    private var session: SessionController?
    private var voiceController: RouteVoiceController?
    private var navigationController: NavigationController?
    private var rerouting = false
    private var activeRouteId: RouteId?
    private var listener: PickupNavigationListener?
    private var subscriptions = Set<AnyCancellable>()
    private var lastRawTimestamp: Date?
    private var hasProgress = false

    func requestRoute(
        origin: RouteCoordinate,
        destination: RouteCoordinate,
        result: @escaping (PickupNavigationRoute?, String?) -> Void
    ) {
        MainActor.assumeIsolated {
            cancelRouteRequest()
            previewRoutes = nil
            let waypoints = [origin, destination].map {
                Waypoint(coordinate: CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude))
            }
            let options = NavigationRouteOptions(waypoints: waypoints, locale: Self.locale, distanceUnit: .kilometer)
            options.includesAlternativeRoutes = false
            options.includesSpokenInstructions = true
            let generation = requestGeneration
            let fetch = Self.provider.mapboxNavigation.routingProvider().calculateRoutes(options: options)
            request = fetch
            Task { @MainActor [weak self] in
                let routes = try? await fetch.value
                guard let self, self.requestGeneration == generation else { return }
                self.request = nil
                guard let routes, let preview = Self.model(routes.mainRoute.route) else {
                    result(nil, "Не удалось построить автомобильный маршрут. Попробуй ещё раз")
                    return
                }
                self.previewRoutes = routes
                result(preview, nil)
            }
        }
    }

    func cancelRouteRequest() {
        requestGeneration += 1
        request?.cancel()
        request = nil
    }

    func start(listener: PickupNavigationListener) {
        MainActor.assumeIsolated {
            let authorization = CLLocationManager().authorizationStatus
            guard let previewRoutes, authorization == .authorizedAlways || authorization == .authorizedWhenInUse else {
                listener.onFailure()
                return
            }
            guard self.listener == nil else { return }
            self.listener = listener
            MapBattery.begin()
            activeRouteId = previewRoutes.mainRoute.routeId
            let sdk = Self.provider.mapboxNavigation
            let session = sdk.tripSession()
            self.session = session
            let navigation = sdk.navigation()
            navigationController = navigation
            startVoice()

            navigation.locationMatching
                .receive(on: DispatchQueue.main)
                .sink { [weak self] in self?.updateLocation($0) }
                .store(in: &subscriptions)
            session.navigationRoutes
                .compactMap { $0?.mainRoute }
                .receive(on: DispatchQueue.main)
                .sink { [weak self] in self?.updateRoute($0) }
                .store(in: &subscriptions)
            navigation.routeProgress
                .compactMap { $0?.routeProgress }
                .receive(on: DispatchQueue.main)
                .sink { [weak self] in self?.updateProgress($0) }
                .store(in: &subscriptions)
            navigation.waypointsArrival
                .filter { $0.event is WaypointArrivalStatus.Events.ToFinalDestination }
                .receive(on: DispatchQueue.main)
                .sink { [weak self] _ in self?.listener?.onArrival() }
                .store(in: &subscriptions)
            navigation.rerouting
                .receive(on: DispatchQueue.main)
                .sink { [weak self] in self?.updateRerouting($0) }
                .store(in: &subscriptions)
            navigation.errors
                .filter { $0 is NavigatorErrors.FailedToSetRoute }
                .receive(on: DispatchQueue.main)
                .sink { [weak self] _ in
                    guard let self else { return }
                    if self.hasProgress {
                        self.rerouting = false
                        MainActor.assumeIsolated { self.startVoice() }
                        self.listener?.onReroute(status: .failed)
                    } else {
                        self.listener?.onFailure()
                    }
                }
                .store(in: &subscriptions)

            session.startActiveGuidance(with: previewRoutes, startLegIndex: 0)
        }
    }

    func stop() {
        MainActor.assumeIsolated {
            if listener != nil { MapBattery.end() }
            listener = nil
            subscriptions.removeAll()
            stopVoice()
            navigationController = nil
            rerouting = false
            session?.setToIdle()
            session = nil
            activeRouteId = nil
            lastRawTimestamp = nil
            hasProgress = false
            previewRoutes = nil
        }
    }

    func isVoiceMuted() -> Bool {
        UserDefaults.standard.bool(forKey: Self.mutePreference)
    }

    func setVoiceMuted(muted: Bool) {
        MainActor.assumeIsolated {
            UserDefaults.standard.set(muted, forKey: Self.mutePreference)
            if muted { stopVoice() }
            else { startVoice() }
        }
    }

    @MainActor
    private func startVoice() {
        guard let navigationController, voiceController == nil, !rerouting, !isVoiceMuted() else { return }
        let synthesizer = MultiplexedSpeechSynthesizer(
            mapboxSpeechApiConfiguration: Self.provider.coreConfig.credentials.speech,
            skuTokenProvider: Self.provider.skuTokenProvider.skuToken
        )
        synthesizer.locale = Self.locale
        synthesizer.muted = false
        voiceController = RouteVoiceController(
            routeProgressing: navigationController.routeProgress,
            rerouteSoundTrigger: Empty<Void, Never>().eraseToAnyPublisher(),
            speechSynthesizer: synthesizer
        )
    }

    @MainActor
    private func stopVoice() {
        voiceController?.speechSynthesizer.muted = true
        voiceController?.speechSynthesizer.interruptSpeaking()
        voiceController = nil
    }

    @MainActor
    private func updateLocation(_ matching: MapMatchingState) {
        let raw = matching.location
        guard raw.timestamp != lastRawTimestamp,
              (-1...5).contains(Date().timeIntervalSince(raw.timestamp)),
              (0...65).contains(raw.horizontalAccuracy) else { return }
        lastRawTimestamp = raw.timestamp
        let location = matching.enhancedLocation
        let position = RouteCoordinate(latitude: location.coordinate.latitude, longitude: location.coordinate.longitude)
        let fix = MapLocationSample(
            latitude: raw.coordinate.latitude, longitude: raw.coordinate.longitude,
            accuracyMeters: raw.horizontalAccuracy,
            capturedAtMillis: Int64(raw.timestamp.timeIntervalSince1970 * 1000),
            speedMetersPerSecond: raw.speed, batteryPercent: MapBattery.percent
        )
        listener?.onLocation(position: position, bearing: location.course, fix: fix)
    }

    private func updateRoute(_ route: NavigationRoute) {
        guard route.routeId != activeRouteId, let model = Self.model(route.route) else { return }
        activeRouteId = route.routeId
        listener?.onRouteChanged(route: model)
    }

    private func updateProgress(_ progress: RouteProgress) {
        guard progress.routeId == activeRouteId else { return }
        hasProgress = true
        let leg = progress.currentLegProgress
        let step = progress.upcomingStep ?? (leg.currentStep.maneuverType == .arrive ? leg.currentStep : nil)
        listener?.onProgress(progress: PickupNavigationProgress(
            distanceMeters: max(0, progress.distanceRemaining),
            durationSeconds: max(0, progress.durationRemaining),
            maneuverDistanceMeters: max(0, leg.currentStepProgress.distanceRemaining),
            street: step?.maneuverType == .arrive ? nil : step?.names?.first,
            instruction: step?.instructions,
            maneuverType: step?.maneuverType.rawValue,
            maneuverDirection: step?.maneuverDirection?.rawValue
        ))
    }

    private func updateRerouting(_ status: ReroutingStatus) {
        MainActor.assumeIsolated {
            switch status.event {
            case is ReroutingStatus.Events.FetchingRoute:
                rerouting = true
                stopVoice()
                listener?.onReroute(status: .fetching)
            case is ReroutingStatus.Events.Failed:
                rerouting = false
                startVoice()
                listener?.onReroute(status: .failed)
            case is ReroutingStatus.Events.Fetched, is ReroutingStatus.Events.Interrupted:
                rerouting = false
                startVoice()
                listener?.onReroute(status: .finished)
            default:
                break
            }
        }
    }

    private static func model(_ route: Route) -> PickupNavigationRoute? {
        guard let coordinates = route.shape?.coordinates, coordinates.count >= 2 else { return nil }
        return PickupNavigationRoute(
            path: coordinates.map { RouteCoordinate(latitude: $0.latitude, longitude: $0.longitude) },
            distanceMeters: route.distance,
            durationSeconds: route.expectedTravelTime
        )
    }
}
