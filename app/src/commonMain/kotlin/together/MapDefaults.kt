package together

fun togetherMapStyleJson(dark: Boolean): String = MapDefaults.standardStyleJson(dark)

internal object MapDefaults {
    fun standardStyleJson(dark: Boolean): String {
        val textColor = if (dark) "#dedfe6" else "#424954"
        val haloColor = if (dark) "#242732" else "#f7f5f0"
        return """{
            "version":8,
            "glyphs":"mapbox://fonts/mapbox/{fontstack}/{range}.pbf",
            "sources":{"together-streets":{"type":"vector","url":"mapbox://mapbox.mapbox-streets-v8"}},
            "imports":[{"id":"basemap","url":"mapbox://styles/mapbox/standard","config":{
                "font":"Manrope",
                "lightPreset":"${if (dark) "night" else "day"}",
                "showPlaceLabels":false,"showRoadLabels":false,
                "showPointOfInterestLabels":false,"showTransitLabels":false,"showLandmarkIcons":false,
                "show3dBuildings":false,"show3dTrees":false,"show3dLandmarks":false
            }}],
            "layers":[
                {
                    "id":"together-place-labels","type":"symbol","source":"together-streets","source-layer":"place_label","slot":"top",
                    "filter":["any",["!",["has","worldview"]],["==",["get","worldview"],"all"],["in","US",["coalesce",["get","worldview"],""]]],
                    "layout":{
                        "text-field":["coalesce",["get","name_ru"],["get","name"],""],
                        "text-transform":"lowercase","text-font":["Manrope Bold","Arial Unicode MS Regular"],
                        "text-size":["interpolate",["linear"],["zoom"],3,12,10,14,16,17],
                        "symbol-sort-key":["coalesce",["get","symbolrank"],99]
                    },
                    "paint":{"text-color":"$textColor","text-halo-color":"$haloColor","text-halo-width":1.2}
                },
                {
                    "id":"together-natural-labels","type":"symbol","source":"together-streets","source-layer":"natural_label","slot":"top",
                    "filter":["any",["!",["has","worldview"]],["==",["get","worldview"],"all"],["in","US",["coalesce",["get","worldview"],""]]],
                    "layout":{
                        "text-field":["coalesce",["get","name_ru"],["get","name"],""],
                        "text-transform":"lowercase","text-font":["Manrope Regular","Arial Unicode MS Regular"],
                        "text-size":12
                    },
                    "paint":{"text-color":"$textColor","text-halo-color":"$haloColor","text-halo-width":1}
                },
                {
                    "id":"together-road-labels","type":"symbol","source":"together-streets","source-layer":"road","slot":"top","minzoom":9,
                    "filter":["any",["has","name"],["has","ref"]],
                    "layout":{
                        "symbol-placement":"line","symbol-spacing":300,
                        "text-field":["coalesce",["get","name_ru"],["get","name"],["get","ref"],""],
                        "text-transform":"lowercase",
                        "text-font":["Manrope Regular","Arial Unicode MS Regular"],
                        "text-size":["interpolate",["linear"],["zoom"],9,10,15,12,18,14]
                    },
                    "paint":{"text-color":"$textColor","text-halo-color":"$haloColor","text-halo-width":1.1}
                }
            ]
        }"""
    }

    const val latitude = 45.03547
    const val longitude = 38.975313
    const val zoom = 12.5
}
