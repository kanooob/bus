package com.example

import com.example.data.remote.GitHubUpdaterService
import com.example.data.remote.IdelisWebScraperService
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdelisWebScraperTest {

    private val service = IdelisWebScraperService()
    private val updater = GitHubUpdaterService()

    @Test
    fun testAutocompleteHtmlParsing() {
        val sampleHtml = """
            <li class="col-12 ui-menu-item btn-light" data-value="Bosquet" tabindex="-1">
                <a style="cursor:pointer" class="d-block m-3" data-pole="Bosquet">Bosquet</a>
            </li>
            <li class="col-12 ui-menu-item btn-light" data-value="Place Verdun Bayard" tabindex="-1">
                <a style="cursor:pointer" class="d-block m-3" data-pole="Place Verdun Bayard">Place Verdun Bayard</a>
            </li>
            <li class="col-12 ui-menu-item btn-light" data-value="Place Verdun" tabindex="-1">
                <a style="cursor:pointer" class="d-block m-3" data-pole="Place Verdun">Place Verdun</a>
            </li>
        """.trimIndent()

        val doc = Jsoup.parse(sampleHtml)
        val elements = doc.select("li[data-value], li[data-pole], a[data-pole]")
        val poles = elements.mapNotNull { it.attr("data-pole").takeIf { p -> p.isNotBlank() } ?: it.attr("data-value") }.distinct()

        assertEquals(3, poles.size)
        assertEquals("Bosquet", poles[0])
        assertEquals("Place Verdun Bayard", poles[1])
        assertEquals("Place Verdun", poles[2])
    }

    @Test
    fun testStopMonitoringHtmlParsing() {
        val sampleHtml = """
            <div class="ligne-group">
                <div class="row">
                    <div class="col-12 border-0 mt-2">
                        <img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" />
                    </div>
                </div>
                <div class="row">
                    <div class="col-12 mt-2">
                        <span class="text-black-50"> Direction: PAU Gare de Pau -  Arrêt: Pl. d'Espagne - Bosquet Quai A - </span>
                    </div>
                </div>
                <div class="row">
                    <div class="col-3 pr-1">
                        <div class="p-1 text-center border rounded text-white bg-primary">
                            <img alt="" class="img-realtime mr-1" src="https://www.idelis.fr/typo3conf/ext/kg_package/Resources/Public/images/realtime_white.gif">6 min
                        </div>
                    </div>
                    <div class="col-3 pr-1">
                        <div class="p-1 text-center border rounded ">33 min</div>
                    </div>
                    <div class="col-3 pr-1">
                        <div class="p-1 text-center border rounded ">15:41</div>
                    </div>
                </div>
            </div>
        """.trimIndent()

        val doc = Jsoup.parse(sampleHtml)
        val group = doc.selectFirst(".ligne-group")
        assertNotNull(group)

        val img = group!!.selectFirst("img.picto-ligne")
        assertNotNull(img)
        assertEquals("Ligne F", img!!.attr("alt"))

        val dirSpan = group.selectFirst("span.text-black-50")
        assertNotNull(dirSpan)
        assertTrue(dirSpan!!.text().contains("Direction: PAU Gare de Pau"))
        assertTrue(dirSpan.text().contains("Arrêt: Pl. d'Espagne - Bosquet Quai A"))

        val timeBoxes = group.select(".p-1.text-center.border, .border.rounded")
        assertEquals(3, timeBoxes.size)
        assertTrue(timeBoxes[0].hasClass("bg-primary"))
        assertTrue(timeBoxes[0].text().contains("6 min"))
        assertEquals("33 min", timeBoxes[1].text().trim())
        assertEquals("15:41", timeBoxes[2].text().trim())
    }

    @Test
    fun testStopNotServedDetectionAndFiltering() {
        val mixedHtml = """
            <div class="alert alert-warning">Cet arrêt n'est pas desservi par la ligne T1 jusqu'à nouvel ordre.</div>
            <div class="ligne-group">
                <div class="row">
                    <div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/T1.png" alt="Ligne T1" /></div>
                </div>
                <div class="row">
                    <div class="col-12"><span class="text-black-50">Direction: PAU Cité Multimédia</span></div>
                </div>
                <div class="row">
                    <div class="col-12"><div class="p-1 text-center border rounded">Cet arrêt n'est pas desservi</div></div>
                </div>
            </div>
            <div class="ligne-group">
                <div class="row">
                    <div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" /></div>
                </div>
                <div class="row">
                    <div class="col-12"><span class="text-black-50">Direction: PAU Gare de Pau - Arrêt: Bosquet</span></div>
                </div>
                <div class="row">
                    <div class="col-3 pr-1">
                        <div class="p-1 text-center border rounded text-white bg-primary">4 min</div>
                    </div>
                </div>
            </div>
        """.trimIndent()

        val result = service.parseStopMonitoringHtml("Bosquet", mixedHtml)
        assertTrue(result.isStopNotServed)
        assertNotNull(result.notServedMessage)
        assertEquals(1, result.departures.size)
        assertEquals("F", result.departures[0].lineRef)
        assertEquals("4 min", result.departures[0].timeText)
        assertEquals(1, result.notServedEntries.size)
        assertEquals("T1", result.notServedEntries[0].lineRef)
        assertEquals("PAU Cité Multimédia", result.notServedEntries[0].direction)
    }

    @Test
    fun testNotServedSchedulesExtractionStripsRepeatedPhrase() {
        val html = """
            <div class="ligne-group">
                <div class="row">
                    <div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/6.png" alt="Ligne 6" /></div>
                </div>
                <div class="row">
                    <div class="col-12"><span class="text-black-50">Direction: PAU Bosquet - Arrêt: Pau Université -</span></div>
                </div>
                <div class="row">
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded">Cet arrêt n'est pas desservi [09:34]</div></div>
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded">Cet arrêt n'est pas desservi [09:53]</div></div>
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded">Cet arrêt n'est pas desservi [10:09]</div></div>
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded">Cet arrêt n'est pas desservi [10:31]</div></div>
                </div>
            </div>
            <div class="ligne-group">
                <div class="row">
                    <div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" /></div>
                </div>
                <div class="row">
                    <div class="col-12"><span class="text-black-50">Direction: PAU Gare de Pau</span></div>
                </div>
                <div class="row">
                    <div class="col-3 pr-1"><div class="p-1 text-center border rounded text-white bg-primary">5 min</div></div>
                </div>
            </div>
        """.trimIndent()

        val result = service.parseStopMonitoringHtml("Pau Université", html)
        assertTrue(result.isStopNotServed)
        assertEquals(null, result.notServedMessage)
        assertEquals(1, result.departures.size)
        assertEquals("F", result.departures[0].lineRef)

        // Seule la ligne/direction ayant "Cet arrêt n'est pas desservi" apparaît dans notServedEntries
        assertEquals(1, result.notServedEntries.size)
        val entry = result.notServedEntries[0]
        assertEquals("6", entry.lineRef)
        assertEquals("Ligne 6", entry.lineName)
        assertEquals("PAU Bosquet", entry.direction)
        assertEquals(listOf("09:34", "09:53", "10:09", "10:31"), entry.times)
    }

    @Test
    fun testNotServedStripsAccessibilityNoticeAndKeepsOnlyQuaiIfPresent() {
        val html = """
            <div class="ligne-group">
                <div class="row">
                    <div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/T1.png" alt="Ligne T1" /></div>
                </div>
                <div class="row">
                    <div class="col-12">
                        <span class="text-black-50">
                            Direction: PAU Cite Multimedia -  Arrêt: JURANCON LP A. Campa
                            <span>L'arrêt est accessible aux personnes à mobilité réduite</span>
                        </span>
                    </div>
                </div>
                <div class="row">
                    <div class="col-12"><div class="p-1 text-center border rounded">Cet arrêt n'est pas desservi [14:12]</div></div>
                </div>
            </div>
            <div class="ligne-group">
                <div class="row">
                    <div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" /></div>
                </div>
                <div class="row">
                    <div class="col-12">
                        <span class="text-black-50">
                            Direction: PAU Gare de Pau - Arrêt: Pl. d'Espagne - Bosquet Quai B
                        </span>
                    </div>
                </div>
                <div class="row">
                    <div class="col-12"><div class="p-1 text-center border rounded">Cet arrêt n'est pas desservi [14:25]</div></div>
                </div>
            </div>
        """.trimIndent()

        val result = service.parseStopMonitoringHtml("LP A. Campa", html)
        assertTrue(result.isStopNotServed)
        assertEquals(2, result.notServedEntries.size)

        val entryWithoutQuai = result.notServedEntries[0]
        assertEquals("PAU Cite Multimedia", entryWithoutQuai.direction)
        assertFalse(entryWithoutQuai.direction.contains("JURANCON", ignoreCase = true))
        assertFalse(entryWithoutQuai.direction.contains("accessible", ignoreCase = true))
        assertEquals(listOf("14:12"), entryWithoutQuai.times)

        val entryWithQuai = result.notServedEntries[1]
        assertEquals("PAU Gare de Pau (Quai B)", entryWithQuai.direction)
        assertEquals(listOf("14:25"), entryWithQuai.times)

        val (dir2, quai2) = service.parseDirectionAndQuai(
            "Direction: PAU Bosquet - Arrêt: Pau Gare (L’arrêt n'est pas accessible aux personnes à mobilité réduite.)"
        )
        assertEquals("PAU Bosquet", dir2)
        assertEquals("Pau Gare", quai2)
    }

    @Test
    fun testInfosTraficHtmlParsing() {
        val sampleHtml = """
            <div class="alert-item">
                <div class="alert-pictos">
                    <img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" />
                    <img class="picto-ligne" src="/fileadmin/user_upload/pictos/T1.png" alt="Ligne T1" />
                </div>
                <h4 class="alert-title">Travaux Rue Barthou</h4>
                <p class="alert-description">Déviation mise en place du 12 au 20 novembre.</p>
                <a href="/?type=778&tx_deviation=42" class="btn">Voir le plan de déviation</a>
            </div>
        """.trimIndent()

        val alerts = service.parseInfosTraficHtml(sampleHtml)
        assertEquals(1, alerts.size)
        val alert = alerts[0]
        assertEquals("Travaux Rue Barthou", alert.title)
        assertEquals("Déviation mise en place du 12 au 20 novembre.", alert.description)
        assertEquals(listOf("F", "T1"), alert.affectedLines)
        assertEquals(
            listOf(
                "https://www.idelis.fr/fileadmin/user_upload/pictos/F.png",
                "https://www.idelis.fr/fileadmin/user_upload/pictos/T1.png"
            ),
            alert.affectedLinePictos
        )
        assertEquals("https://www.idelis.fr/?type=778&tx_deviation=42", alert.deviationLink)
    }

    @Test
    fun testGitHubUpdaterVersionAndRepoParsing() {
        val (owner, repo) = updater.parseOwnerAndRepo("https://github.com/kanooob/bus")
        assertEquals("kanooob", owner)
        assertEquals("bus", repo)

        assertTrue(updater.isNewerVersion("v1.0.1", "1.0"))
        assertTrue(updater.isNewerVersion("v2.0", "1.9.9"))
        assertTrue(updater.isNewerVersion("release-2.2.0", "2.1.0"))
        assertTrue(updater.isNewerVersion("v2.2.0-beta1", "2.1.0"))
        assertFalse(updater.isNewerVersion("v1.0", "1.0"))
        assertFalse(updater.isNewerVersion("0.9.5", "1.0"))
    }

    @Test
    fun testReleaseNotesFormatting() {
        val raw = "## Nouveautés\r\n- **Mode 45s** ajouté\r\n* `Fix` réseau"
        val formatted = com.example.data.remote.formatReleaseNotesForDisplay(raw)
        assertEquals("Nouveautés\n• Mode 45s ajouté\n• Fix réseau", formatted)
    }

    @Test
    fun testProgressiveSearchQueriesIncludesFullThenCleanedThenFewWords() {
        val queries = com.example.data.repository.StopSearchMatcher.buildProgressiveSearchQueries(
            rawStopName = "PAU Pl. d'Espagne - Bosquet Quai C"
        )
        assertTrue(queries.isNotEmpty())
        assertEquals("PAU Pl. d'Espagne - Bosquet Quai C", queries[0])
        assertTrue(queries.contains("PAU Pl. d'Espagne - Bosquet"))
        assertTrue(queries.contains("Pl. d'Espagne - Bosquet"))
        assertTrue(queries.any { it.contains("Espagne") && it.contains("Bosquet") })
        assertTrue(queries.contains("Bosquet"))
    }

    @Test
    fun testSelectMostSimilarWebStopPicksBestMatch() {
        val candidates = listOf(
            com.example.data.model.IdelisWebStop(pole = "Mairie de Pau", name = "Mairie de Pau"),
            com.example.data.model.IdelisWebStop(pole = "Mairie de Billère", name = "Mairie de Billère"),
            com.example.data.model.IdelisWebStop(pole = "Mairie de Lons", name = "Mairie de Lons")
        )
        val best = com.example.data.repository.StopSearchMatcher.selectMostSimilarWebStop(
            targetStopName = "BILLÈRE Mairie",
            candidates = candidates
        )
        assertNotNull(best)
        assertEquals("Mairie de Billère", best?.pole)

        val hospitalCandidates = listOf(
            com.example.data.model.IdelisWebStop(pole = "Lycée Mitterrand", name = "Lycée Mitterrand"),
            com.example.data.model.IdelisWebStop(pole = "Hôpital François Mitterrand", name = "Hôpital François Mitterrand")
        )
        val bestHospital = com.example.data.repository.StopSearchMatcher.selectMostSimilarWebStop(
            targetStopName = "PAU Hôpital F. Mitterrand",
            candidates = hospitalCandidates
        )
        assertEquals("Hôpital François Mitterrand", bestHospital?.pole)
    }

    @Test
    fun testDirectPlanPdfPrioritizedOverOverviewLink() {
        val html = """
            <div class="alert-item">
                <h4 class="alert-title">Déviation Avenue Gaston Phoebus</h4>
                <p class="alert-description">Arrêt non desservi.</p>
                <a href="/?type=778">Plus d'informations</a>
                <a href="/fileadmin/user_upload/deviations/plan_phoebus.pdf">Voir le plan</a>
            </div>
        """.trimIndent()

        val alerts = service.parseInfosTraficHtml(html)
        assertEquals(1, alerts.size)
        assertEquals(
            "https://www.idelis.fr/fileadmin/user_upload/deviations/plan_phoebus.pdf",
            alerts[0].deviationLink
        )
    }

    @Test
    fun testGetInfosTraficResolvesOverviewToDirectPlanAndFiltersOlderThanOneMonth() = kotlinx.coroutines.runBlocking {
        val nowCal = java.util.Calendar.getInstance(com.example.data.remote.GtfsScheduleIndex.PARIS_TZ)
        val recentFmt = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.FRANCE).apply {
            timeZone = com.example.data.remote.GtfsScheduleIndex.PARIS_TZ
        }
        val recentCal = (nowCal.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_MONTH, -5) }
        val oldCal = (nowCal.clone() as java.util.Calendar).apply { add(java.util.Calendar.MONTH, -2) }
        val recentDateStr = recentFmt.format(recentCal.time)
        val oldDateStr = recentFmt.format(oldCal.time)

        val feedHtml = """
            <div class="alert-item">
                <h4 class="alert-title">Travaux Rue Carnot</h4>
                <span class="alert-date">En cours • idelis.fr</span>
                <p class="alert-description">Déviation depuis le $recentDateStr.</p>
                <a href="/?type=778">Plus d'informations</a>
            </div>
            <div class="alert-item">
                <h4 class="alert-title">Anciens travaux terminés</h4>
                <span class="alert-date">$oldDateStr</span>
                <p class="alert-description">Info datant du $oldDateStr.</p>
                <a href="/fileadmin/old_plan.pdf">Plan</a>
            </div>
        """.trimIndent()

        val overviewHtml = """
            <div class="container">
                <article class="deviation-item">
                    <h3>Travaux Rue Carnot</h3>
                    <p>Plan de déviation applicable immédiatement.</p>
                    <a href="/fileadmin/user_upload/plans/plan_carnot.pdf">Télécharger le plan</a>
                </article>
                <article class="deviation-item">
                    <h3>Travaux Avenue Trespoey</h3>
                    <a href="/fileadmin/user_upload/plans/plan_trespoey.pdf">Télécharger le plan</a>
                </article>
            </div>
        """.trimIndent()

        val mockClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = if (url.contains("type=778")) overviewHtml else feedHtml
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.create(null, body))
                    .build()
            }
            .build()

        val testScraper = IdelisWebScraperService(client = mockClient)
        val result = testScraper.getInfosTrafic()
        assertTrue(result.isSuccess)
        val alerts = result.getOrNull().orEmpty()
        assertEquals(1, alerts.size)
        assertEquals("Travaux Rue Carnot", alerts[0].title)
        assertEquals("", alerts[0].publishedDate)
        assertEquals(
            "https://www.idelis.fr/fileadmin/user_upload/plans/plan_carnot.pdf",
            alerts[0].deviationLink
        )
    }

    @Test
    fun testAlertWithinOneMonthDateParsing() {
        val nowCal = java.util.Calendar.getInstance(com.example.data.remote.GtfsScheduleIndex.PARIS_TZ).apply {
            clear()
            set(2026, java.util.Calendar.NOVEMBER, 18, 12, 0, 0)
        }
        assertTrue(service.isAlertWithinOneMonth("Travaux récents", "Depuis le 25/10/2026", "", nowCal = nowCal))
        assertTrue(service.isAlertWithinOneMonth("Travaux prolongés", "Du 01/09/2026 au 30/11/2026", "", nowCal = nowCal))
        assertTrue(service.isAlertWithinOneMonth("Travaux sans année", "Du 12 au 20 novembre", "", nowCal = nowCal))
        assertFalse(service.isAlertWithinOneMonth("Ancienne déviation", "Du 10 septembre 2026", "", nowCal = nowCal))
        assertFalse(service.isAlertWithinOneMonth("Vieille alerte", "", "", rawDateAttr = "2026-10-01", nowCal = nowCal))
        assertEquals("", service.cleanPublishedDate("En cours • idelis.fr"))
        assertEquals("18/11/2026", service.cleanPublishedDate("18/11/2026"))
    }

    @Test
    fun testParseCurrentPeriodFromHtmlIgnoresLegends() {
        val htmlWithLegendAndActiveBanner = """
            <html>
              <body>
                <div class="header-periode">Aujourd'hui : Période Orange</div>
                <div class="legende">
                    Les périodes : Période Orange (scolaire), Période Bleue (vacances), Période Grise (samedi), Période Verte (dimanche).
                </div>
              </body>
            </html>
        """.trimIndent()

        assertEquals(
            com.example.data.model.IdelisPeriod.ORANGE,
            service.parseCurrentPeriodFromHtml(htmlWithLegendAndActiveBanner)
        )

        val legendOnlyHtml = """
            <div class="legende">Orange Bleue Grise Verte</div>
        """.trimIndent()
        assertEquals(null, service.parseCurrentPeriodFromHtml(legendOnlyHtml))
    }

    @Test
    fun testQuaiOnlyExtractionAndBosquetPlaceDEspagneParsing() {
        val html = """
            <div class="ligne-group">
                <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/F.png" alt="Ligne F" /></div></div>
                <div class="row"><div class="col-12"><span class="text-black-50"> Direction: PAU Gare de Pau -  Arrêt: Pl. d'Espagne - Bosquet Quai A - </span></div></div>
                <div class="row"><div class="col-3"><div class="p-1 text-center border rounded text-white bg-primary">2 min</div></div></div>
                <div class="row"><div class="col-12"><span class="text-black-50"> Direction: PAU Hôpital F. Mitterrand -  Arrêt: Pl. d'Espagne - Bosquet Quai B - </span></div></div>
                <div class="row"><div class="col-3"><div class="p-1 text-center border rounded text-white bg-primary">4 min</div></div></div>
            </div>
            <div class="ligne-group">
                <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/5.png" alt="Ligne 5" /></div></div>
                <div class="row"><div class="col-12"><span class="text-black-50"> Direction: MAZERES-LEZONS L'Arriou -  Arrêt: Gare de Pau Quai C - </span></div></div>
                <div class="row"><div class="col-3"><div class="p-1 text-center border rounded text-white bg-primary">7 min</div></div></div>
            </div>
            <div class="ligne-group">
                <div class="row"><div class="col-12"><img class="picto-ligne" src="/fileadmin/user_upload/pictos/6.png" alt="Ligne 6" /></div></div>
                <div class="row"><div class="col-12"><span class="text-black-50"> Direction: PAU Bosquet -  Arrêt: Pau Université - </span></div></div>
                <div class="row"><div class="col-3"><div class="p-1 text-center border rounded text-white bg-primary">9 min</div></div></div>
            </div>
        """.trimIndent()

        val parsed = service.parseStopMonitoringHtml("Bosquet", html)
        assertEquals(4, parsed.departures.size)

        assertEquals("PAU Gare de Pau", parsed.departures[0].direction)
        assertEquals("Quai A", parsed.departures[0].stopQuai)

        assertEquals("PAU Hôpital F. Mitterrand", parsed.departures[1].direction)
        assertEquals("Quai B", parsed.departures[1].stopQuai)

        assertEquals("MAZERES-LEZONS L'Arriou", parsed.departures[2].direction)
        assertEquals("Quai C", parsed.departures[2].stopQuai)

        assertEquals("PAU Bosquet", parsed.departures[3].direction)
        assertEquals(null, parsed.departures[3].stopQuai)

        val comparisons = service.convertToDepartureComparisons(parsed.departures, "Bosquet")
        assertEquals("PAU Gare de Pau (Quai A)", comparisons[0].destinationName)
        assertEquals("PAU Hôpital F. Mitterrand (Quai B)", comparisons[1].destinationName)
        assertEquals("MAZERES-LEZONS L'Arriou (Quai C)", comparisons[2].destinationName)
        assertEquals("PAU Bosquet", comparisons[3].destinationName)

        assertEquals("Quai A", IdelisWebScraperService.extractQuaiLabel("Pl. d'Espagne - Bosquet Quai A"))
        assertEquals("Quai 1", IdelisWebScraperService.extractQuaiLabel("Verdun Camou Quai 1"))
        assertEquals(null, IdelisWebScraperService.extractQuaiLabel("Quai du Gave"))
        assertEquals(null, IdelisWebScraperService.extractQuaiLabel("Pl. d'Espagne"))
    }

    @Test
    fun testAutocompleteByLatLngHtmlParsing() {
        val sampleFragment = """
            <li class="col-12 ui-menu-item btn-light" data-value="Clemenceau" id="ui-id-5" tabindex="-1">
            <a style="cursor:pointer" class="d-block m-3" data-pole="Clemenceau">  Clemenceau  </a>
            </li>
            <li class="col-12 ui-menu-item btn-light" data-value="Bosquet" id="ui-id-6" tabindex="-1">
            <a style="cursor:pointer" class="d-block m-3" data-pole="Bosquet">Bosquet</a>
            </li>
            <li class="col-12 ui-menu-item btn-light" data-value="Clemenceau" id="ui-id-7" tabindex="-1">
            <a style="cursor:pointer" class="d-block m-3" data-pole="Clemenceau">Doublon</a>
            </li>
        """.trimIndent()

        val parsed = service.parseAutocompleteByLatLngHtml(sampleFragment)
        assertEquals(2, parsed.size)
        assertEquals("Clemenceau", parsed[0].pole)
        assertEquals("Clemenceau", parsed[0].name)
        assertEquals("Bosquet", parsed[1].pole)
        assertEquals("Bosquet", parsed[1].name)
    }

    @Test
    fun testAutocompleteByLatLngHttpRequestHeadersAndFormBody() = kotlinx.coroutines.runBlocking {
        var capturedUrl: String? = null
        var capturedMethod: String? = null
        var capturedContentType: String? = null
        var capturedUserAgent: String? = null
        var capturedXRequestedWith: String? = null
        var capturedReferer: String? = null
        var capturedOrigin: String? = null
        val capturedParams = mutableMapOf<String, String>()

        val mockClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedUrl = req.url.toString()
                capturedMethod = req.method
                capturedContentType = req.header("Content-Type")
                capturedUserAgent = req.header("User-Agent")
                capturedXRequestedWith = req.header("X-Requested-With")
                capturedReferer = req.header("Referer")
                capturedOrigin = req.header("Origin")
                val body = req.body as? okhttp3.FormBody
                if (body != null) {
                    for (i in 0 until body.size) {
                        capturedParams[body.name(i)] = body.value(i)
                    }
                }
                val html = """
                    <li class="col-12 ui-menu-item btn-light" data-value="Clemenceau" id="ui-id-5" tabindex="-1">
                    <a style="cursor:pointer" class="d-block m-3" data-pole="Clemenceau">Clemenceau</a>
                    </li>
                    <li class="col-12 ui-menu-item btn-light" data-value="Bosquet" id="ui-id-6" tabindex="-1">
                    <a style="cursor:pointer" class="d-block m-3" data-pole="Bosquet">Bosquet</a>
                    </li>
                """.trimIndent()
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.create(null, html))
                    .build()
            }
            .build()

        val testService = IdelisWebScraperService(client = mockClient)
        val result = testService.autocompleteByLatLng(43.295492, -0.368481)

        assertTrue(result.isSuccess)
        assertEquals("https://www.idelis.fr/?type=777", capturedUrl)
        assertEquals("POST", capturedMethod)
        assertEquals("application/x-www-form-urlencoded; charset=UTF-8", capturedContentType)
        assertEquals(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/154.0.0.0 Safari/537.36",
            capturedUserAgent
        )
        assertEquals("XMLHttpRequest", capturedXRequestedWith)
        assertEquals("https://www.idelis.fr/", capturedReferer)
        assertEquals("https://www.idelis.fr", capturedOrigin)
        assertEquals("autocomplete_byLatLng", capturedParams["requete"])
        assertEquals("43.295492", capturedParams["requete_val[coords][latitude]"])
        assertEquals("-0.368481", capturedParams["requete_val[coords][longitude]"])

        val stops = result.getOrThrow()
        assertEquals(2, stops.size)
        assertEquals("Clemenceau", stops[0].pole)
        assertEquals("Clemenceau", stops[0].name)
        assertEquals("Bosquet", stops[1].pole)
    }
}
