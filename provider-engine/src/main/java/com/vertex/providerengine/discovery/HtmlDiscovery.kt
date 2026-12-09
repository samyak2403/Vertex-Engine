package com.vertex.providerengine.discovery

import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.PaginationInfo
import com.vertex.providerengine.models.PaginationStrategy
import com.vertex.providerengine.parser.HtmlParseBundle
import com.vertex.providerengine.parser.HtmlParser
import com.vertex.providerengine.parser.PaginationParser

data class HtmlDiscoveryResult(
    val bundle: HtmlParseBundle,
    val pagination: PaginationInfo
)

class HtmlDiscovery {
    fun analyze(
        html: String,
        baseUrl: String,
        customRules: CustomSelectorRules = CustomSelectorRules(),
        enableDeepDomClustering: Boolean = true
    ): HtmlDiscoveryResult {
        val bundle = HtmlParser.parse(
            html = html,
            baseUrl = baseUrl,
            customRules = customRules,
            enableDeepDomClustering = enableDeepDomClustering
        )
        val effectiveBase = bundle.effectiveBaseUrl.ifBlank { baseUrl }
        val defaultPagination = PaginationParser.parseHtmlPagination(bundle.document, effectiveBase)
        val pagination = if (!bundle.domClusters.customNextPageUrl.isNullOrBlank()) {
            PaginationInfo(
                supported = true,
                strategy = PaginationStrategy.CUSTOM_SELECTOR,
                nextPageUrl = bundle.domClusters.customNextPageUrl,
                detectedPageUrls = listOf(bundle.domClusters.customNextPageUrl)
            )
        } else {
            defaultPagination
        }
        return HtmlDiscoveryResult(
            bundle = bundle,
            pagination = pagination
        )
    }
}
