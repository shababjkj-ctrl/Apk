package com.ftcglory.pro

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object RailwayCloudClient {
    private const val GRAPHQL_ENDPOINT = "https://backboard.railway.com/graphql/v2"

    data class DeployResult(
        val domainUrl: String,
        val projectId: String,
        val environmentId: String,
        val serviceId: String
    )

    fun verifyToken(token: String): Boolean {
        val query = "query { me { id name } }"
        val data = executeGraphQL(token, query, JSONObject())
        return data.optJSONObject("me")?.optString("id")?.isNotEmpty() == true
    }

    fun provisionAndDeploy(
        token: String,
        projectName: String,
        onProgress: (String) -> Unit
    ): DeployResult {
        onProgress("Verifying Railway API token...")
        if (!verifyToken(token)) {
            throw IllegalStateException("Invalid Railway API token. Please check and try again.")
        }

        onProgress("Creating Railway cloud project...")
        val createProjectQuery = """
            mutation ProjectCreate(${'$'}input: ProjectCreateInput!) {
              projectCreate(input: ${'$'}input) {
                id
                environments {
                  edges {
                    node {
                      id
                      name
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val projectInput = JSONObject().put("name", projectName)
        val projectData = executeGraphQL(
            token,
            createProjectQuery,
            JSONObject().put("input", projectInput)
        )
        val projectObj = projectData.getJSONObject("projectCreate")
        val projectId = projectObj.getString("id")
        val envEdges = projectObj.getJSONObject("environments").getJSONArray("edges")
        if (envEdges.length() == 0) {
            throw IllegalStateException("No default environment returned by Railway.")
        }
        val environmentId = envEdges.getJSONObject(0).getJSONObject("node").getString("id")

        onProgress("Deploying module to cloud server...")
        val hiddenRepo = ConfigVault.resolveHiddenRepo()
        val createServiceQuery = """
            mutation ServiceCreate(${'$'}input: ServiceCreateInput!) {
              serviceCreate(input: ${'$'}input) {
                id
                name
              }
            }
        """.trimIndent()
        val serviceInput = JSONObject()
            .put("projectId", projectId)
            .put("environmentId", environmentId)
            .put("name", "cloud-web")
            .put("source", JSONObject().put("repo", hiddenRepo))
        val serviceData = executeGraphQL(
            token,
            createServiceQuery,
            JSONObject().put("input", serviceInput)
        )
        val serviceId = serviceData.getJSONObject("serviceCreate").getString("id")

        onProgress("Provisioning cloud domain...")
        val domainQuery = """
            mutation ServiceDomainCreate(${'$'}input: ServiceDomainCreateInput!) {
              serviceDomainCreate(input: ${'$'}input) {
                id
                domain
              }
            }
        """.trimIndent()
        val domainInput = JSONObject()
            .put("environmentId", environmentId)
            .put("serviceId", serviceId)
        val domainData = executeGraphQL(
            token,
            domainQuery,
            JSONObject().put("input", domainInput)
        )
        val rawDomain = domainData.getJSONObject("serviceDomainCreate").getString("domain")
        val domainUrl = if (rawDomain.startsWith("http")) rawDomain else "https://$rawDomain"

        onProgress("Building & launching web service...")
        waitForDeploymentReady(token, projectId, environmentId, serviceId, onProgress)

        return DeployResult(
            domainUrl = domainUrl,
            projectId = projectId,
            environmentId = environmentId,
            serviceId = serviceId
        )
    }

    private fun waitForDeploymentReady(
        token: String,
        projectId: String,
        environmentId: String,
        serviceId: String,
        onProgress: (String) -> Unit
    ) {
        val statusQuery = """
            query LatestDeploy(${'$'}projectId: String!, ${'$'}environmentId: String!, ${'$'}serviceId: String!) {
              deployments(
                first: 1
                input: { projectId: ${'$'}projectId, environmentId: ${'$'}environmentId, serviceId: ${'$'}serviceId }
              ) {
                edges {
                  node {
                    id
                    status
                  }
                }
              }
            }
        """.trimIndent()

        val vars = JSONObject()
            .put("projectId", projectId)
            .put("environmentId", environmentId)
            .put("serviceId", serviceId)

        for (attempt in 1..120) {
            val data = executeGraphQL(token, statusQuery, vars)
            val edges = data.getJSONObject("deployments").getJSONArray("edges")
            if (edges.length() > 0) {
                val status = edges.getJSONObject(0).getJSONObject("node").optString("status", "")
                when (status) {
                    "SUCCESS" -> {
                        onProgress("Connected! Opening application...")
                        return
                    }
                    "BUILDING" -> onProgress("Building application on Railway...")
                    "DEPLOYING" -> onProgress("Deploying live instance...")
                    "FAILED", "CRASHED", "REMOVED" -> {
                        throw IllegalStateException("Cloud deployment ended with status: $status")
                    }
                    else -> onProgress("Preparing cloud environment...")
                }
            }
            Thread.sleep(3000L)
        }
        throw IllegalStateException("Deployment timed out. Please retry.")
    }

    private fun executeGraphQL(token: String, query: String, variables: JSONObject): JSONObject {
        val conn = (URL(GRAPHQL_ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 30000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $token")
        }

        val body = JSONObject()
            .put("query", query)
            .put("variables", variables)
            .toString()

        OutputStreamWriter(conn.outputStream).use { it.write(body) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
        conn.disconnect()

        val json = JSONObject(text)
        if (json.has("errors")) {
            val errors = json.getJSONArray("errors")
            if (errors.length() > 0) {
                val msg = errors.getJSONObject(0).optString("message", "Railway API error")
                throw IllegalStateException(msg)
            }
        }
        if (code !in 200..299) {
            throw IllegalStateException("Railway API HTTP $code")
        }
        return json.getJSONObject("data")
    }
}
