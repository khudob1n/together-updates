import CoreLocation
import TogetherKit
import UIKit

// The map owns a separate, high-accuracy foreground manager. This manager is created
// on explicit opt-in while the app is visible and survives tab and lock transitions.
final class TogetherBackgroundLocation: NSObject, BackgroundLocationSource, CLLocationManagerDelegate {
    private static let preference = "together.map.backgroundOwner"
    private weak var sink: BackgroundLocationSink?
    private var manager: CLLocationManager?
    private var probe: CLLocationManager?
    private var refresh: Timer?
    private var lastAccurate = Date.distantPast
    private var lastProbe = Date.distantPast

    func readOptIn() -> String? {
        UserDefaults.standard.string(forKey: Self.preference)
    }

    func writeOptIn(key: String?) {
        UserDefaults.standard.set(key, forKey: Self.preference)
    }

    func start(sink: BackgroundLocationSink) -> String? {
        let manager = CLLocationManager()
        guard manager.authorizationStatus == .authorizedAlways || manager.authorizationStatus == .authorizedWhenInUse,
              manager.accuracyAuthorization == .fullAccuracy else {
            return "В настройках iOS разреши Together точную геопозицию при использовании."
        }
        guard UIApplication.shared.applicationState == .active else {
            return "Открой Together и включи фоновую передачу ещё раз."
        }
        self.sink = sink
        self.manager = manager
        manager.delegate = self
        manager.activityType = .other
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        manager.distanceFilter = 55
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        // When-in-use authorization cannot resume a system-paused session while locked.
        manager.pausesLocationUpdatesAutomatically = false
        MainActor.assumeIsolated { MapBattery.begin() }
        manager.startUpdatingLocation()
        let timer = Timer.scheduledTimer(withTimeInterval: 6 * 60, repeats: true) { [weak self] _ in
            self?.requestFreshFix()
        }
        timer.tolerance = 45
        refresh = timer
        return nil
    }

    func stop() {
        refresh?.invalidate()
        refresh = nil
        sink = nil
        probe?.delegate = nil
        probe?.stopUpdatingLocation()
        probe = nil
        if let manager {
            manager.delegate = nil
            manager.stopUpdatingLocation()
            manager.allowsBackgroundLocationUpdates = false
            MainActor.assumeIsolated { MapBattery.end() }
        }
        manager = nil
        lastAccurate = .distantPast
        lastProbe = .distantPast
    }

    private func requestFreshFix() {
        guard manager != nil, probe == nil, -lastAccurate.timeIntervalSinceNow > 4 * 60,
              -lastProbe.timeIntervalSinceNow > 4 * 60 else { return }
        // The system can suspend timers. Never re-date a cached location to keep a pin alive.
        lastProbe = Date()
        let single = CLLocationManager()
        probe = single
        single.delegate = self
        single.desiredAccuracy = kCLLocationAccuracyHundredMeters
        single.requestLocation()
    }

    func locationManagerDidChangeAuthorization(_ source: CLLocationManager) {
        guard source === manager else { return }
        if source.authorizationStatus == .denied || source.authorizationStatus == .restricted ||
            source.accuracyAuthorization != .fullAccuracy {
            sink?.stopped(reason: "Фоновый режим выключен. Проверь доступ к точной геопозиции в iOS.")
        }
    }

    func locationManager(_ source: CLLocationManager, didFailWithError error: Error) {
        guard source === manager || source === probe else { return }
        if source === probe { probe = nil }
        if (error as? CLError)?.code == .denied {
            sink?.stopped(reason: "Нет доступа к геопозиции. Фоновый режим выключен.")
        }
    }

    func locationManager(_ source: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard source === manager || source === probe else { return }
        if source === probe { probe = nil }
        guard let fix = locations.last(where: {
            (0...100).contains($0.horizontalAccuracy) && (-60...5).contains($0.timestamp.timeIntervalSinceNow)
                && CLLocationCoordinate2DIsValid($0.coordinate)
        }) else {
            requestFreshFix()
            return
        }
        lastAccurate = fix.timestamp
        sink?.location(sample: MapLocationSample(
            latitude: fix.coordinate.latitude, longitude: fix.coordinate.longitude,
            accuracyMeters: fix.horizontalAccuracy, capturedAtMillis: Int64(fix.timestamp.timeIntervalSince1970 * 1000),
            speedMetersPerSecond: fix.speed, batteryPercent: MainActor.assumeIsolated { MapBattery.percent }
        ))
    }
}
