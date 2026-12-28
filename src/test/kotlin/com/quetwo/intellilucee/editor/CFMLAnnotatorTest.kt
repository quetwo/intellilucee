package com.quetwo.intellilucee.editor

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.quetwo.intellilucee.settings.CFMLGlobalSettings
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class CFMLAnnotatorTest : BasePlatformTestCase()
{

    override fun tearDown()
    {
        try
        {
            CFMLGlobalSettings.getInstance().state.syntaxAndErrorHighlighting = true
        }
        finally
        {
            super.tearDown()
        }
    }

    @Test
    fun testValidCFMLCodeProducesNoErrors()
    {
        val code = """
            <cfcomponent displayname="UserService">
                <cffunction name="getUser" access="public" returntype="struct">
                    <cfargument name="userId" type="numeric" required="true">
                    <cfargument name="includeDetails" type="boolean" default="false">
                    <cfset var user = { id: arguments.userId, name: "John Doe" }>
                    <cfif arguments.includeDetails>
                        <cfoutput>Details: #user.name#</cfoutput>
                    <cfelse>
                        <cfoutput>#user.id#</cfoutput>
                    </cfif>
                    <cfreturn user>
                </cffunction>
            </cfcomponent>
        """.trimIndent()

        myFixture.configureByText("valid.cfc", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors in valid CFML code, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testUnclosedTagError()
    {
        val code = """
            <cfif condition>
                <cfset x = 1>
        """.trimIndent()

        myFixture.configureByText("unclosed.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Should report unclosed tag error", errors.any { it.description != null && it.description.contains("Unclosed tag '<cfif>'") })
    }

    @Test
    fun testApostropheInTemplateTextDoesNotHideClosingTags()
    {
        val code = """
            <cfif resubmittedErroredItemCount gt 0>
            <cf_notification type="warning" class="is-light mb-3">
            <strong><cfoutput>#numberFormat(resubmittedErroredItemCount)#</cfoutput></strong>
            errored item<cfif resubmittedErroredItemCount neq 1>s</cfif> from this batch
            <cfif resubmittedErroredItemCount eq 1>has<cfelse>have</cfif> since been re-submitted in
            a later request. <cfif resubmittedErroredItemCount eq 1>It<cfelse>They</cfif> no longer
            appear in the list below -- look' for the resubmission in the Request Log by date.
            </cf_notification>
            </cfif>
        """.trimIndent()

        myFixture.configureByText("apostrophe.cfm", code)
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for valid template text containing an apostrophe, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testTemplateTagsInsideStringsAndCommentsDoNotAffectTagMatching()
    {
        val code = """
            <cfif condition>
                <cfscript>var markup = "</cfif>";</cfscript>
                <cfoutput>#"</cfif>"#</cfoutput>
                <!--- </cfif> --->
                <div title="don't close </cfif>">content</div>
                <cfquery>SELECT name -- query ends here </cfquery>
            </cfif>
        """.trimIndent()

        myFixture.configureByText("masked_tags.cfm", code)
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected fake tags in strings and comments to be ignored, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testUnmatchedClosingTagError()
    {
        val code = """
            <cfset x = 1>
            </cfif>
        """.trimIndent()

        myFixture.configureByText("unmatched.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Should report unmatched closing tag error", errors.any { it.description != null && it.description.contains("Unmatched closing tag '</cfif>'") })
    }

    @Test
    fun testMismatchedClosingTagError()
    {
        val code = """
            <cfif condition>
                <cfset x = 1>
            </cffunction>
        """.trimIndent()

        myFixture.configureByText("mismatched.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Should report mismatched closing tag error", errors.any { it.description != null && it.description.contains("Mismatched closing tag '</cffunction>', expected '</cfif>'") })
    }

    @Test
    fun testContextRestrictedTagsErrors()
    {
        val code = """
            <cfelse>
            <cfcatch>
            <cfcase value="1">
            <cfargument name="arg1">
        """.trimIndent()

        myFixture.configureByText("bad_context.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Should report cfelse outside cfif error", errors.any { it.description != null && it.description.contains("<cfelse>' must be inside a '<cfif>' tag") })
        assertTrue("Should report cfcatch outside cftry error", errors.any { it.description != null && it.description.contains("<cfcatch>' must be inside a '<cftry>' tag") })
        assertTrue("Should report cfcase outside cfswitch error", errors.any { it.description != null && it.description.contains("<cfcase>' must be inside a '<cfswitch>' tag") })
        assertTrue("Should report cfargument outside cffunction error", errors.any { it.description != null && it.description.contains("<cfargument>' must be inside a '<cffunction>' tag") })
    }

    @Test
    fun testMissingRequiredAttributeError()
    {
        val code = """
            <cffunction access="public">
                <cfargument type="string">
            </cffunction>
        """.trimIndent()

        myFixture.configureByText("missing_attr.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Should report missing name attribute on cffunction", errors.any { it.description != null && it.description.contains("Tag '<cffunction>' requires a 'name' attribute") })
        assertTrue("Should report missing name attribute on cfargument", errors.any { it.description != null && it.description.contains("Tag '<cfargument>' requires a 'name' attribute") })
    }

    @Test
    fun testDuplicateFunctionArgumentError()
    {
        val code = """
            function calculate(a, b, a) {
                return a + b;
            }
        """.trimIndent()

        myFixture.configureByText("dup_arg.cfs", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Should report duplicate argument error", errors.any { it.description != null && it.description.contains("Duplicate argument 'a' in function 'calculate'") })
    }

    @Test
    fun testUnclosedHashExpressionError()
    {
        val code = """
            <cfset msg = "Hello #name and more">
        """.trimIndent()

        myFixture.configureByText("unclosed_hash.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Should report unclosed hash expression error", errors.any { it.description != null && it.description.contains("Unclosed hash expression") })
    }

    @Test
    fun testPoundSignOutsideCfoutputDoesNotProduceError()
    {
        val code = """
            <div>This is item #1 on the list, color is #FF0000, and channel is #general.</div>
            <p>Welcome to our page #</p>
        """.trimIndent()

        myFixture.configureByText("pound_plain_text.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for pound signs outside cfoutput, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testPoundSignInsideCfoutputReportsUnclosedHashError()
    {
        val code = """
            <cfoutput>
                <div>Hello #name and welcome!</div>
            </cfoutput>
        """.trimIndent()

        myFixture.configureByText("unclosed_hash_cfoutput.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Should report unclosed hash error inside cfoutput", errors.any { it.description != null && it.description.contains("Unclosed hash expression") })
    }

    @Test
    fun testPoundSignInsideCfoutputValidInterpolationProducesNoError()
    {
        val code = """
            <cfoutput>
                <div>Hello #name# and welcome!</div>
                <div>Escaped ## pound signs ##</div>
            </cfoutput>
        """.trimIndent()

        myFixture.configureByText("valid_cfoutput.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for valid hash expressions inside cfoutput, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCustomTagsWithoutClosingTagsDoNotProduceErrors()
    {
        val code = """
            <cfif isTrue>
                <cf_customheader title="Test Page">
                <div>Content here</div>
                <cf_customfooter>
            </cfif>
            <cf_standalone_tag attr1="val1" attr2="val2">
        """.trimIndent()

        myFixture.configureByText("custom_tags_unclosed.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for custom tags without closing tags, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCustomTagsWithClosingTagsProduceNoErrors()
    {
        val code = """
            <cf_my_wrapper param="1">
                <p>Hello world</p>
            </cf_my_wrapper>
        """.trimIndent()

        myFixture.configureByText("custom_tags_paired.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for properly closed custom tags, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCfmoduleWithoutClosingTagProducesNoErrors()
    {
        val code = """
            <!--- get stP structure --->
            <cfmodule template="/functions/mod_base.cfm" action="init" confirm_type="SIGN" order_type="TRANSFER" privilege="investing.view">
            <cfscript>
                stP.o.get_portfolio = get_portfolio;
            </cfscript>
            <!--- A closing tag in a comment must not pair with cfmodule. </cfmodule> --->
        """.trimIndent()

        myFixture.configureByText("module_without_closer.cfm", code)
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("A standalone <cfmodule> invocation should not be reported as unclosed, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCfmoduleWithClosingTagProducesNoErrors()
    {
        val code = """
            <cfmodule template="wrapper.cfm">
                <cfoutput>#value#</cfoutput>
            </cfmodule>
        """.trimIndent()

        myFixture.configureByText("module_with_closer.cfm", code)
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("A paired <cfmodule> invocation should parse without errors, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testEmptyCfifBlockAndCommentsOnlyProducesNoErrors()
    {
        val code = """
            <cfif condition>
                <!--- just a comment --->
            </cfif>

            <cfif condition2>
            </cfif>

            <cfif condition3>
                <!--- First comment --->
                <!--- Second nested comment <!--- deep ---> --->
            <cfelseif condition4>
                <!--- comment inside cfelseif --->
            <cfelse>
                <!--- comment inside cfelse --->
            </cfif>

            <cfif isSomething>
                <!-- HTML comment inside cfif -->
            </cfif>

            <cfif checkSomething>
                // single line comment
                /* multi line
                   comment */
            </cfif>
        """.trimIndent()

        myFixture.configureByText("empty_cfif.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for cfif with no executable code, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testScriptIfWithEmptyBodyOrCommentsOnlyProducesNoErrors()
    {
        val code = """
            function testIf() {
                if (true) {
                    // comment only
                }

                if (false) {
                    /* block comment only */
                }

                if (condition) {
                } else if (other) {
                    // comment
                } else {
                    /* comment */
                }
            }
        """.trimIndent()

        myFixture.configureByText("empty_script_if.cfs", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for script if with no executable code, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testDisabledSyntaxAndErrorHighlightingSuppressesAnnotations()
    {
        CFMLGlobalSettings.getInstance().state.syntaxAndErrorHighlighting = false

        val code = """
            <cfif condition>
                <cfset msg = "Hello #name">
            </cffunction>
        """.trimIndent()

        myFixture.configureByText("disabled.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("No errors should be reported when syntax and error highlighting is disabled", errors.isEmpty())
    }

    @Test
    fun testDocumentedStandaloneTagsDoNotRequireClosingTags()
    {
        val code = """
            <cfif condition>
                <cfajaximport>
                <cfajaxproxy>
                <cfclientsettings>
                <cfdbinfo type="Tables" name="tableInfo">
                <cferror type="exception" template="error.cfm">
                <cfforward template="next.cfm">
                <cfinsert datasource="dsn" tablename="users">
                <cflog text="message">
                <cfldap server="localhost" action="query" name="users">
                <cfloginuser name="user" password="password" roles="user">
                <cflogout>
                <cfntauthenticate username="user" password="password" domain="domain">
                <cfobject name="object" type="component" component="Example">
                <cfobjectcache action="clear">
                <cfprint>
                <cftrace>
                <cfupdate datasource="dsn" tablename="users">
                <cfimport taglib="/customtags" prefix="tags">
                <cfcol header="ID" text="id">
                <cfgridcolumn name="id">
                <cfgridrow data="1">
                <cfgridupdate grid="users">
                <cfinput name="username">
                <cfmapitem name="location">
                <cfimapfilter name="mailFilter">
                <cfinvokeargument name="id" value="1">
                <cfexchangefilter name="calendarFilter">
                <cfpdfformparam name="field" value="text">
                <cfpdfparam source="watermark.pdf">
                <cfservletparam name="id" value="1">
                <cfzipparam source="file.txt">
            </cfif>
        """.trimIndent()

        myFixture.configureByText("standalone_tags.cfm", code)
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Documented standalone tags should not be reported as unclosed, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testOptionalCloseTagsAllowStandaloneAndPairedForms()
    {
        val code = """
            <cfhtmlhead text="<title>Title</title>">
            <cfhtmlbody text="<p>Body</p>">
            <cfhtmlhead><title>Wrapped</title></cfhtmlhead>
            <cfhtmlbody><p>Wrapped body</p></cfhtmlbody>
            <cfpdf action="addWatermark" source="source.pdf">
                <cfpdfparam source="watermark.pdf">
            </cfpdf>
            <cfzip action="zip" file="archive.zip">
                <cfzipparam source="file.txt">
            </cfzip>
        """.trimIndent()

        myFixture.configureByText("optional_close_tags.cfm", code)
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Tags that support both standalone and paired forms should parse cleanly, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCfexitDoesNotRequireClosingTag()
    {
        val code = """
            <cfloop from="1" to="5" index="i">
                <cfif i EQ 3>
                    <cfexit method="exitLoop">
                </cfif>
            </cfloop>
        """.trimIndent()

        myFixture.configureByText("cfexit.cfm", code)
        val errors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Standalone <cfexit> inside a loop should not be reported as unclosed, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCfexecuteTagWithNoContentBetweenProducesNoErrors()
    {
        val code = """
            <cfexecute name = "#temp_folder#taskkill_cmd#unique#.bat"
              outputFile = "#temp_folder#output2.txt"
              timeout="2">
            </cfexecute>
        """.trimIndent()

        myFixture.configureByText("execute_empty.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for <cfexecute></cfexecute> with no body content, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCfexecuteTagWithBodyContentProducesNoErrors()
    {
        val code = """
            <cfexecute name="my_app.exe" timeout="10" variable="procOutput">
                arg1 arg2 arg3
            </cfexecute>
        """.trimIndent()

        myFixture.configureByText("execute_with_body.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for <cfexecute> with body, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCfexecuteSelfClosingTagProducesNoErrors()
    {
        val code = """
            <cfexecute name="ping" arguments="localhost" timeout="5" />
        """.trimIndent()

        myFixture.configureByText("execute_self_closing.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for self-closing <cfexecute />, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testUnclosedCfexecuteReportsError()
    {
        val code = """
            <cfexecute name="something.bat" timeout="5">
        """.trimIndent()

        myFixture.configureByText("execute_unclosed.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Should report unclosed cfexecute error", errors.any { it.description != null && it.description.contains("Unclosed tag '<cfexecute>'") })
    }

    @Test
    fun testCfqueryparamWithinCfqueryProducesNoErrors()
    {
        val code = """
            <cfquery name="getUser" datasource="myDSN">
                SELECT * FROM users
                WHERE id = <cfqueryparam value="123" cfsqltype="cf_sql_integer">
                  AND name = <cfqueryparam value="#John#" cfsqltype="cf_sql_varchar" />
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("queryparam.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for <cfqueryparam> (unclosed or self-closing) in <cfquery>, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testSqlInjectionFromHashInCfqueryReportsError()
    {
        val code = """
            <cfquery name="getUser" datasource="myDSN">
                SELECT * FROM users
                WHERE id = #userId#
                  AND name = '#userName#'
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("sqli_hash.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected SQL Injection errors for #...# in cfquery, got: $errors", errors.isNotEmpty())
        val injectionErrors = errors.filter { it.description != null && it.description.contains("SQL Injection Possible") }
        assertEquals(2, injectionErrors.size)
    }

    @Test
    fun testSqlInjectionFromCfoutputInCfqueryReportsError()
    {
        val code = """
            <cfquery name="getUser" datasource="myDSN">
                <cfoutput>
                    SELECT * FROM users WHERE id = 1
                </cfoutput>
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("sqli_cfoutput.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected SQL Injection errors for <cfoutput> inside cfquery, got: $errors", errors.isNotEmpty())
        val injectionErrors = errors.filter { it.description != null && it.description.contains("SQL Injection Possible") }
        assertTrue("Should report SQL Injection Possible for cfoutput tags", injectionErrors.size >= 2)
    }

    @Test
    fun testCfqueryWithCfifAndCfqueryparamProducesNoErrors()
    {
        val code = """
            <cfquery name="getUser" datasource="myDSN">
                SELECT id, name FROM users
                WHERE 1=1
                <cfif structKeyExists(arguments, "status")>
                    AND status = <cfqueryparam value="#arguments.status#" cfsqltype="cf_sql_varchar">
                </cfif>
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("cfif_queryparam.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for <cfif> with <cfqueryparam> in <cfquery>, got: $errors", errors.isEmpty())
    }

    @Test
    fun testCfqueryWithCfifAndHashInSqlReportsError()
    {
        val code = """
            <cfquery name="getUser" datasource="myDSN">
                SELECT id, name FROM users
                WHERE 1=1
                <cfif structKeyExists(arguments, "status")>
                    AND status = '#arguments.status#'
                </cfif>
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("cfif_hash_sqli.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected SQL Injection error for #arguments.status# inside cfif in cfquery, got: $errors",
            errors.any { it.description != null && it.description.contains("SQL Injection Possible") })
    }

    @Test
    fun testCfqueryWithEscapedHashesProducesNoErrors()
    {
        val code = """
            <cfquery name="tempQuery" datasource="myDSN">
                SELECT * FROM ##temp_table
                WHERE tag = 'item ##1'
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("escaped_hash.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for escaped hashes in <cfquery>, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCfquerySqlSyntaxHighlightingApplied()
    {
        val code = """
            <cfquery name="q" datasource="dsn">
                SELECT id, name FROM users WHERE active = 1
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("sql_highlight.cfm", code)
        val highlights = myFixture.doHighlighting()
        val infoHighlights = highlights.filter { it.severity == HighlightSeverity.INFORMATION }
        // Verify information highlights exist for SQL keywords/tokens inside cfquery
        assertTrue("Expected syntax highlighting annotations in cfquery", infoHighlights.isNotEmpty())
    }

    @Test
    fun testCfqueryWithSqlCommentContainingApostropheProducesNoErrors()
    {
        val code = """
            <cfquery name="getUser" datasource="myDSN">
                -- It's a comment with an apostrophe
                SELECT id, name FROM users
                WHERE 1=1
                <cfif structKeyExists(arguments, "status")>
                    AND status = 'active'
                </cfif>
                /* Don't break on block comments either */
                AND type = 'admin'
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("sql_comment_apostrophe.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for SQL comments containing apostrophes in <cfquery>, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testCfqueryWithIfWeveBeenNotifyingComment()
    {
        val code = """
            <cfquery name="qTest" datasource="myDSN">
                SELECT * FROM notifications WHERE count < 10
                -- If we've been notifying
                SELECT id FROM test
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("sql_notifying.cfm", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for <cfquery> with '-- If we\\'ve been notifying', but got: $errors", errors.isEmpty())
    }

    @Test
    fun testSqlInjectionQuickFixConvertToCfqueryparam()
    {
        val code = """
            <cfquery name="getUser" datasource="myDSN">
                SELECT * FROM users WHERE id = <caret>#userId#
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("quickfix_test.cfm", code)
        myFixture.doHighlighting()
        val availableIntentions = myFixture.availableIntentions
        val fixAction = availableIntentions.find { it.text == "Convert to <cfqueryparam>" }
        assertNotNull("Should provide 'Convert to <cfqueryparam>' intention action", fixAction)
        myFixture.launchAction(fixAction!!)
        myFixture.checkResult("""
            <cfquery name="getUser" datasource="myDSN">
                SELECT * FROM users WHERE id = <cfqueryparam value="#userId#">
            </cfquery>
        """.trimIndent())
    }

    @Test
    fun testSqlInjectionQuickFixConvertToCfqueryparamQuoted()
    {
        val code = """
            <cfquery name="getUser" datasource="myDSN">
                SELECT * FROM users WHERE username = '<caret>#username#'
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("quickfix_quoted_test.cfm", code)
        myFixture.doHighlighting()
        val availableIntentions = myFixture.availableIntentions
        val fixAction = availableIntentions.find { it.text == "Convert to <cfqueryparam>" }
        assertNotNull("Should provide 'Convert to <cfqueryparam>' intention action", fixAction)
        myFixture.launchAction(fixAction!!)
        myFixture.checkResult("""
            <cfquery name="getUser" datasource="myDSN">
                SELECT * FROM users WHERE username = <cfqueryparam value="#username#">
            </cfquery>
        """.trimIndent())
    }

    @Test
    fun testSqlInjectionQuickFixIgnoreError()
    {
        val code = """
            <cfquery name="getUser" datasource="myDSN">
                SELECT * FROM users WHERE id = <caret>#userId#
            </cfquery>
        """.trimIndent()

        myFixture.configureByText("quickfix_ignore_test.cfm", code)
        myFixture.doHighlighting()
        val availableIntentions = myFixture.availableIntentions
        val ignoreAction = availableIntentions.find { it.text == "Ignore SQL injection warning" }
        assertNotNull("Should provide 'Ignore SQL injection warning' intention action", ignoreAction)
        myFixture.launchAction(ignoreAction!!)
        
        val newHighlights = myFixture.doHighlighting()
        val errors = newHighlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no SQL injection errors after applying ignore quick fix, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testQueryExecuteSqlHighlightingAndNoErrorsForValidQuery()
    {
        val code = """
            component {
                function getUser(numeric userId) {
                    var result = queryExecute("SELECT id, name FROM users WHERE id = ?", [arguments.userId]);
                    return result;
                }
            }
        """.trimIndent()

        myFixture.configureByText("valid_query_execute.cfc", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for valid queryExecute call, but got: $errors", errors.isEmpty())
        val infoHighlights = highlights.filter { it.severity == HighlightSeverity.INFORMATION }
        assertTrue("Expected SQL highlighting annotations inside queryExecute", infoHighlights.isNotEmpty())
    }

    @Test
    fun testQueryExecutePositionalSqlInjectionReportsError()
    {
        val code = """
            component {
                function getUser(numeric userId) {
                    var result = queryExecute("SELECT id, name FROM users WHERE id = #arguments.userId#");
                    return result;
                }
            }
        """.trimIndent()

        myFixture.configureByText("query_execute_sqli.cfc", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected SQL Injection error for #arguments.userId# in queryExecute, got: $errors",
            errors.any { it.description != null && it.description.contains("SQL Injection Possible") })
    }

    @Test
    fun testQueryExecuteNamedSqlParamInjectionReportsError()
    {
        val code = """
            component {
                function getUser(numeric userId) {
                    var result = queryExecute(params = {}, sql = "SELECT id, name FROM users WHERE id = #arguments.userId#");
                    return result;
                }
            }
        """.trimIndent()

        myFixture.configureByText("query_execute_named_sqli.cfc", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected SQL Injection error for named sql param in queryExecute, got: $errors",
            errors.any { it.description != null && it.description.contains("SQL Injection Possible") })
    }

    @Test
    fun testQueryExecuteNamedColonSqlParamInjectionReportsError()
    {
        val code = """
            component {
                function getUser(numeric userId) {
                    var result = queryExecute(sql: 'SELECT id, name FROM users WHERE id = #arguments.userId#', params: {});
                    return result;
                }
            }
        """.trimIndent()

        myFixture.configureByText("query_execute_named_colon_sqli.cfc", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected SQL Injection error for named sql: param in queryExecute, got: $errors",
            errors.any { it.description != null && it.description.contains("SQL Injection Possible") })
    }

    @Test
    fun testQueryExecuteWithSqlCommentAndApostropheProducesNoErrors()
    {
        val code = """
            component {
                function getUser(numeric userId) {
                    var result = queryExecute("
                        -- If we've been notifying
                        SELECT id, name FROM users WHERE active = 1
                    ", {}, { datasource: "myDSN" });
                    return result;
                }
            }
        """.trimIndent()

        myFixture.configureByText("query_execute_comment_apostrophe.cfc", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no errors for SQL comment with apostrophe in queryExecute, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testQueryExecuteSqlInjectionSuppressedWithComment()
    {
        val code = """
            component {
                function getUser(numeric userId) {
                    // ignore:sql-injection
                    var result = queryExecute("SELECT id, name FROM users WHERE id = #arguments.userId#");
                    return result;
                }
            }
        """.trimIndent()

        myFixture.configureByText("query_execute_ignored.cfc", code)
        val highlights = myFixture.doHighlighting()
        val errors = highlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no SQL injection errors when // ignore:sql-injection is used, but got: $errors", errors.isEmpty())
    }

    @Test
    fun testQueryExecuteQuickFixIgnoreError()
    {
        val code = """
            component {
                function getUser(numeric userId) {
                    var result = queryExecute("SELECT id, name FROM users WHERE id = <caret>#arguments.userId#");
                    return result;
                }
            }
        """.trimIndent()

        myFixture.configureByText("query_execute_quickfix_ignore.cfc", code)
        myFixture.doHighlighting()
        val availableIntentions = myFixture.availableIntentions
        val ignoreAction = availableIntentions.find { it.text == "Ignore SQL injection warning" }
        assertNotNull("Should provide 'Ignore SQL injection warning' intention action", ignoreAction)
        myFixture.launchAction(ignoreAction!!)

        val newHighlights = myFixture.doHighlighting()
        val errors = newHighlights.filter { it.severity == HighlightSeverity.ERROR }
        assertTrue("Expected no SQL injection errors after applying ignore quick fix to queryExecute, but got: $errors", errors.isEmpty())
    }
}
