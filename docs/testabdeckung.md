# Testabdeckung (REQ-QA-007)

Diese Datei mappt jede Anforderung (`REQ-*`) aus `docs/finanzuebersicht-spec-v1.md` auf mindestens einen automatisierten Test.
Die Zuordnung wird durch `SpecCoverageTest` geprüft (Existenz der REQ-IDs und der referenzierten Testmethoden).

| REQ | Automatisierte Tests (Klasse#Methode) |
|---|---|
| REQ-ACC-001 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ACC-002 | OllamaServiceLocalOnlyTest#externalEndpointIsBlockedWithoutNetworkCall, LocalOnlyConfigTest#outboundNetworkCodeIsRestrictedToLocalOllamaService |
| REQ-ACC-003 | LocalOnlyConfigTest#templatesAndStaticAssetsHaveNoExternalRuntimeDependencies, LocalOnlyConfigTest#outboundNetworkCodeIsRestrictedToLocalOllamaService |
| REQ-ACC-004 | WebUiIntegrationTest#demoSeedAndRunProcessesEndToEnd, WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus |
| REQ-ACC-005 | CategoryServiceTest#consolidationUpdatesInterpretedCsvsAndOverrides |
| REQ-ACC-006 | WorkspaceIsolationTest#demoModeUsesDedicatedDemoDirectoryWithoutMixingProductiveData, WebUiIntegrationTest#demoSeedAndRunProcessesEndToEnd |
| REQ-ACC-007 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus |
| REQ-ACC-008 | WebUiIntegrationTest#invalidPdfIsMarkedAsClarification, MappingPipelineIntegrationTest#unknownPdfWithoutMapping_usesOllamaToCreateMappingAndSortsAfterValidation |
| REQ-ACC-009 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts |
| REQ-ACC-010 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts, WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus |
| REQ-ACC-011 | WebUiIntegrationTest#analysisPeriodFilterLimitsBookings, WebUiIntegrationTest#invalidCustomPeriodShowsValidationAndExportCarriesPeriod |
| REQ-ACC-012 | AnalysisBalancesTest#manualRateChangesAreShownSegmentedAndRetroactively, WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable |
| REQ-AN-001 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts, WebUiIntegrationTest#analysisPeriodFilterLimitsBookings |
| REQ-APP-001 | LocalOnlyConfigTest#pomHasNoTelemetryDependenciesAndProjectIsDeliverableAsJar |
| REQ-APP-002 | WebUiIntegrationTest#dashboardLoads |
| REQ-APP-003 | WorkspaceIsolationTest#configuredSubdirectoriesStayInsideWorkdir |
| REQ-APP-004 | OllamaServiceLocalOnlyTest#onlyLocalEndpointsAreAllowed, LocalOnlyConfigTest#serverAndOllamaAreBoundToLocalhostOnly |
| REQ-APP-005 | WebUiIntegrationTest#demoSeedAndRunProcessesEndToEnd |
| REQ-APP-006 | WebUiIntegrationTest#dashboardLoads, WebUiIntegrationTest#invalidPdfIsMarkedAsClarification |
| REQ-APP-007 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-APP-008 | WebUiIntegrationTest#invalidPdfIsMarkedAsClarification |
| REQ-APP-009 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted, WebUiIntegrationTest#dashboardLoads |
| REQ-APP-010 | LocalOnlyConfigTest#serverAndOllamaAreBoundToLocalhostOnly |
| REQ-APP-011 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-APP-012 | WebUiIntegrationTest#dashboardLoads |
| REQ-CAT-001 | CategoryServiceTest#baselineTaxonomyIsPersistedLocally |
| REQ-CAT-002 | CategoryServiceTest#newCategoryIsPersistedWithSanitizedReason |
| REQ-CAT-003 | CategoryServiceTest#consolidationUpdatesInterpretedCsvsAndOverrides |
| REQ-CAT-004 | WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable |
| REQ-CAT-005 | WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable |
| REQ-CAT-006 | OllamaServiceLocalOnlyTest#externalEndpointIsBlockedWithoutNetworkCall, CategoryServiceTest#newCategoryIsPersistedWithSanitizedReason |
| REQ-CAT-007 | CategoryServiceTest#newCategoryIsPersistedWithSanitizedReason |
| REQ-CAT-008 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts, WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable |
| REQ-CONF-001 | LocalOnlyConfigTest#serverAndOllamaAreBoundToLocalhostOnly |
| REQ-CONF-002 | LocalOnlyConfigTest#serverAndOllamaAreBoundToLocalhostOnly |
| REQ-DATA-010 | WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable, PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-DATA-011 | CategoryServiceTest#newCategoryIsPersistedWithSanitizedReason, PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-DATA-012 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted, PipelineServiceTest#bookingIdsRemainStableWhenAnEarlierRowIsInserted, WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable |
| REQ-DATA-013 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts, PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-GOAL-001 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted, WebUiIntegrationTest#demoSeedAndRunProcessesEndToEnd |
| REQ-LLM-001 | OllamaServiceLocalOnlyTest#onlyLocalEndpointsAreAllowed, OllamaServiceLocalOnlyTest#externalEndpointIsBlockedWithoutNetworkCall |
| REQ-LLM-002 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus |
| REQ-LLM-003 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus |
| REQ-LLM-004 | OllamaServiceLocalOnlyTest#externalEndpointIsBlockedWithoutNetworkCall |
| REQ-LLM-005 | LocalOnlyConfigTest#outboundNetworkCodeIsRestrictedToLocalOllamaService |
| REQ-LLM-006 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus |
| REQ-LLM-007 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus, OllamaServiceLocalOnlyTest#onlyLocalEndpointsAreAllowed |
| REQ-M4L-001 | MappingServiceTest#learnsProfileFromConfirmationAndAppliesItAgain |
| REQ-M4L-002 | MappingServiceTest#learnsProfileFromConfirmationAndAppliesItAgain, MappingPipelineIntegrationTest#unknownPdfWithoutMapping_usesOllamaToCreateMappingAndSortsAfterValidation |
| REQ-M4L-003 | MappingServiceTest#applicationLogContainsNoRawFinancialData, LocalOnlyConfigTest#outboundNetworkCodeIsRestrictedToLocalOllamaService |
| REQ-M4L-004 | MappingServiceTest#profileVersionIncrementsOnUpdateAndCanBeDisabledDeleted |
| REQ-M4L-005 | MappingServiceTest#lowConfidenceOrUnknownLeadsToClarification, MappingPipelineIntegrationTest#unknownPdfWithoutMapping_usesOllamaToCreateMappingAndSortsAfterValidation |
| REQ-M4L-006 | MappingServiceTest#applicationLogContainsNoRawFinancialData, MappingServiceTest#learnsProfileFromConfirmationAndAppliesItAgain |
| REQ-M4L-010 | MappingServiceTest#sameBankAndLayoutReuseOneProfileEvenWhenVariantWasRequested, MappingServiceTest#changedStatementLayoutCreatesASeparateMappingVariant, MappingServiceTest#listingProfilesConsolidatesLegacyDuplicatesWithTheSameLearnedFormat |
| REQ-OFF-001 | OllamaServiceLocalOnlyTest#onlyLocalEndpointsAreAllowed, LocalOnlyConfigTest#outboundNetworkCodeIsRestrictedToLocalOllamaService |
| REQ-OFF-002 | OllamaServiceLocalOnlyTest#externalEndpointIsBlockedWithoutNetworkCall, LocalOnlyConfigTest#outboundNetworkCodeIsRestrictedToLocalOllamaService |
| REQ-OFF-003 | LocalOnlyConfigTest#serverAndOllamaAreBoundToLocalhostOnly |
| REQ-OFF-004 | WorkspaceIsolationTest#configuredSubdirectoriesStayInsideWorkdir, LocalOnlyConfigTest#serverAndOllamaAreBoundToLocalhostOnly |
| REQ-OPS-001 | WebUiIntegrationTest#dashboardLoads |
| REQ-PRIV-001 | SpecCoverageTest#everySpecRequirementIsMappedToAnExistingAutomatedTest |
| REQ-PRIV-002 | LocalOnlyConfigTest#logsAndTestFixturesContainNoRealFinancialData |
| REQ-PRIV-003 | LocalOnlyConfigTest#logsAndTestFixturesContainNoRealFinancialData |
| REQ-PRIV-004 | LocalOnlyConfigTest#serverAndOllamaAreBoundToLocalhostOnly |
| REQ-PRIV-010 | LocalOnlyConfigTest#serverAndOllamaAreBoundToLocalhostOnly, LocalOnlyConfigTest#outboundNetworkCodeIsRestrictedToLocalOllamaService |
| REQ-PRIV-011 | LocalOnlyConfigTest#logsAndTestFixturesContainNoRealFinancialData |
| REQ-PRIV-012 | LocalOnlyConfigTest#pomHasNoTelemetryDependenciesAndProjectIsDeliverableAsJar |
| REQ-PRIV-013 | LocalOnlyConfigTest#templatesAndStaticAssetsHaveNoExternalRuntimeDependencies |
| REQ-PRIV-014 | LocalOnlyConfigTest#outboundNetworkCodeIsRestrictedToLocalOllamaService, OllamaServiceLocalOnlyTest#externalEndpointIsBlockedWithoutNetworkCall |
| REQ-PRIV-015 | LocalOnlyConfigTest#pomHasNoTelemetryDependenciesAndProjectIsDeliverableAsJar |
| REQ-QA-001 | LocalOnlyConfigTest#logsAndTestFixturesContainNoRealFinancialData, PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-QA-002 | WorkspaceIsolationTest#demoModeUsesDedicatedDemoDirectoryWithoutMixingProductiveData, WebUiIntegrationTest#demoSeedAndRunProcessesEndToEnd |
| REQ-QA-003 | WorkspaceIsolationTest#demoModeUsesDedicatedDemoDirectoryWithoutMixingProductiveData |
| REQ-QA-004 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts, MappingServiceTest#learnsProfileFromConfirmationAndAppliesItAgain, CategoryServiceTest#consolidationUpdatesInterpretedCsvsAndOverrides |
| REQ-QA-005 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-QA-006 | LocalOnlyConfigTest#outboundNetworkCodeIsRestrictedToLocalOllamaService, LocalOnlyConfigTest#serverAndOllamaAreBoundToLocalhostOnly |
| REQ-QA-007 | SpecCoverageTest#everySpecRequirementIsMappedToAnExistingAutomatedTest |
| REQ-SEC-002 | LocalOnlyConfigTest#logsAndTestFixturesContainNoRealFinancialData |
| REQ-ST1-001 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST1-002 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST1-003 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST2-001 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST2-002 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST2-003 | MetadataExtractorTest#extractsLabeledMetadata |
| REQ-ST2-004 | NameNormalizerTest#normalizesGermanCharactersAndSpaces, NameNormalizerTest#collapsesSpecialCharacters, NameNormalizerTest#normalizesIban |
| REQ-ST2-005 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST2-006 | MetadataExtractorTest#extractsLabeledMetadata, MappingServiceTest#learnsProfileFromConfirmationAndAppliesItAgain, MappingPipelineIntegrationTest#unknownPdfWithoutMapping_usesOllamaToCreateMappingAndSortsAfterValidation |
| REQ-ST2-007 | MetadataExtractorTest#marksIncompleteWhenMissing, MappingPipelineIntegrationTest#unknownPdfWithoutMapping_usesOllamaToCreateMappingAndSortsAfterValidation |
| REQ-ST2-008 | WebUiIntegrationTest#invalidPdfIsMarkedAsClarification, MappingPipelineIntegrationTest#unknownPdfWithoutMapping_usesOllamaToCreateMappingAndSortsAfterValidation |
| REQ-ST2-009 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST2-010 | MappingPipelineIntegrationTest#unknownPdfWithoutMapping_usesOllamaToCreateMappingAndSortsAfterValidation, PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST2-011 | MappingPipelineIntegrationTest#unknownPdfWithoutMapping_usesOllamaToCreateMappingAndSortsAfterValidation, PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST2-012 | MappingPipelineIntegrationTest#clarificationRetry_usesOllamaAgainAndSortsAfterFailure |
| REQ-ST3-001 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted, PipelineServiceTest#sortedGiroTypeControlsConversionWhenPdfMetadataClaimsDepot, PipelineServiceTest#depotHoldingsAndCashBalancesAreBothConvertedWhenSortedAsGiro |
| REQ-ST3-002 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST3-003 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST3-004 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted, PipelineServiceTest#emptyBookingExtractionWritesHeaderOnlyCsv, PipelineServiceTest#depotHoldingsAndCashBalancesAreBothConvertedWhenSortedAsGiro |
| REQ-ST3-005 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST3-006 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted, PipelineServiceTest#sortedGiroTypeControlsConversionWhenPdfMetadataClaimsDepot, PipelineServiceTest#depotHoldingsAndCashBalancesAreBothConvertedWhenSortedAsGiro |
| REQ-ST3-007 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST3-008 | PipelineServiceTest#depotHoldingsAndCashBalancesAreBothConvertedWhenSortedAsGiro |
| REQ-ST4-001 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST4-002 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST4-003 | PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST4-004 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts |
| REQ-ST4-005 | OllamaServiceLocalOnlyTest#localOllamaClassificationIsValidated, PipelineServiceTest#demoEndToEndCreatesSortedConvertedAndInterpreted |
| REQ-ST4-006 | WebUiIntegrationTest#reinterpretKeepsConvertedAndRebuildsInterpretedOnly |
| REQ-ST4-007 | WebUiIntegrationTest#demoSeedAndRunProcessesEndToEnd, AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts |
| REQ-ST4-008 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts |
| REQ-ST4-010 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts, AnalysisBalancesTest#manualRateChangesAreShownSegmentedAndRetroactively |
| REQ-ST4-011 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts |
| REQ-ST4-012 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts, AnalysisBalancesTest#depotForecastNetsFeesAndTaxesAndIncludesTransactionOnlyAccounts |
| REQ-ST4-013 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus, AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts |
| REQ-ST4-014 | AnalysisBalancesTest#legacyCsvUsesBankNameFromItsStagePathWhenBankColumnIsBlank |
| REQ-TEST-001 | LocalOnlyConfigTest#logsAndTestFixturesContainNoRealFinancialData |
| REQ-TEST-002 | LocalOnlyConfigTest#logsAndTestFixturesContainNoRealFinancialData |
| REQ-UI-001 | WebUiIntegrationTest#dashboardLoads, WebUiIntegrationTest#invalidPdfIsMarkedAsClarification |
| REQ-UI-002 | WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable, WebUiIntegrationTest#csvViewShowsHeadersForEmptyFilesAndExplainsMissingRows |
| REQ-UI-003 | WebUiIntegrationTest#analysisPeriodFilterLimitsBookings, WebUiIntegrationTest#analysisSupportsKontoTypKategorieGegenparteiFilter |
| REQ-UI-004 | WebUiIntegrationTest#categoriesPageSupportsProposeAndConsolidation, WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable |
| REQ-UI-005 | LocalOnlyConfigTest#templatesAndStaticAssetsHaveNoExternalRuntimeDependencies |
| REQ-UI-006 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus |
| REQ-UI-007 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus |
| REQ-UI-008 | WebUiIntegrationTest#invalidPdfIsMarkedAsClarification, WebUiIntegrationTest#dashboardLoads |
| REQ-UI-009 | WebUiIntegrationTest#analysisPeriodFilterLimitsBookings |
| REQ-UI-010 | WebUiIntegrationTest#invalidCustomPeriodShowsValidationAndExportCarriesPeriod |
| REQ-UI-011 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus |
| REQ-UI-012 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus, AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts |
| REQ-UI-013 | WebUiIntegrationTest#analysisRendersThreeDistinctChartsAndLocalOllamaStatus, AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts |
| REQ-UI-014 | WebUiIntegrationTest#analysisPeriodFilterLimitsBookings |
| REQ-UI-015 | WebUiIntegrationTest#invalidCustomPeriodShowsValidationAndExportCarriesPeriod |
| REQ-UI-016 | WebUiIntegrationTest#analysisPeriodFilterLimitsBookings |
| REQ-UI-017 | WebUiIntegrationTest#invalidCustomPeriodShowsValidationAndExportCarriesPeriod |
| REQ-UI-018 | WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable, AnalysisBalancesTest#analysisUsesLatestDepotPositionAndDoesNotSumHistoricalSnapshots |
| REQ-UI-019 | WebUiIntegrationTest#csvViewShowsHeadersForEmptyFilesAndExplainsMissingRows |
| REQ-ZINS-001 | AnalysisBalancesTest#manualRateChangesAreShownSegmentedAndRetroactively |
| REQ-ZINS-002 | WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable, AnalysisBalancesTest#manualRateChangesAreShownSegmentedAndRetroactively |
| REQ-ZINS-003 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts, AnalysisBalancesTest#manualRateChangesAreShownSegmentedAndRetroactively |
| REQ-ZINS-004 | AnalysisBalancesTest#manualRateChangesAreShownSegmentedAndRetroactively |
| REQ-ZINS-005 | AnalysisBalancesTest#interpretedSaldoDrivesInterestWealthAndForecasts |
| REQ-ZINS-006 | WebUiIntegrationTest#rebuildCsvViewOverridesAndLocalChatErrorAreAvailable |
| REQ-M4L-009 | MappingManualAndDryRunTest#manualSaveAndDryRun_workWithSyntheticPdf |
| REQ-LLM-001 | OllamaServiceLocalOnlyTest#extractMetadataReportsHttpErrorDetail, OllamaServiceLocalOnlyTest#localOllamaClassificationIsValidated |
