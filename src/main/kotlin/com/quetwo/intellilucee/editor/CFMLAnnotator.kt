package com.quetwo.intellilucee.editor

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.codeInspection.util.IntentionName
import com.intellij.lang.Language
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.TokenType
import com.quetwo.intellilucee.model.CFMLModelParser
import com.quetwo.intellilucee.parser.CFMLLexer
import com.quetwo.intellilucee.parser.CFMLTokenTypes
import com.quetwo.intellilucee.psi.CFMLPsiFile
import com.quetwo.intellilucee.settings.CFMLGlobalSettings
import java.util.regex.Pattern

class CFMLAnnotator : Annotator
{

    companion object
    {
        private val VOID_TAGS = setOf(
            "cfset", "cfelse", "cfelseif", "cfparam", "cfinclude", "cfabort", "cfreturn", "cfbreak", "cfcontinue", "cfexit",
            "cfargument", "cfproperty", "cfdump", "cfheader", "cflocation", "cfthrow", "cfrethrow",
            "cfdirectory", "cffile", "cfmailparam", "cfhttpparam", "cfprocparam", "cfprocresult", "cfqueryparam",
            "cfpop", "cffeed", "cfftp", "cfimage", "cfcontent", "cfcookie", "cfsetting",
            "cfassociate", "cfregistry", "cfschedule", "cfcollection", "cfindex", "cfsearch",
            "cfchartdata", "cfapplication",
            "cfajaximport", "cfajaxproxy", "cfclientsettings", "cfdbinfo", "cferror", "cfforward",
            "cfinsert", "cflog", "cfldap", "cfloginuser", "cflogout", "cfntauthenticate", "cfobject",
            "cfobjectcache", "cfprint", "cftrace", "cfupdate", "cfimport",
            "cfcol", "cfgridcolumn", "cfgridrow", "cfgridupdate", "cfinput", "cfmapitem", "cfimapfilter",
            "cfinvokeargument", "cfexchangefilter", "cfpdfformparam", "cfpdfparam", "cfservletparam", "cfzipparam"
        )

        private val OPTIONAL_CLOSE_TAGS = setOf("cfmodule", "cfhtmlhead", "cfhtmlbody", "cfpdf", "cfzip")

        private val EXPRESSION_TAGS = setOf(
            "cfset", "cfif", "cfelseif", "cfreturn", "cfbreak", "cfcontinue", "cfabort", "cfthrow", "cfrethrow"
        )

        /**
         * Tags that evaluate/process hash expressions (#...#) within their body content.
         */
        private val VARIABLE_PROCESSING_BODY_TAGS = setOf(
            "cfoutput", "cfmail", "cfsavecontent", "cfxml", "cfdocument",
            "cfdocumentsection", "cfdocumentitem", "cfpdf", "cfreport", "cfchart",
            "cfchartseries", "cfchartdata", "cftable", "cfgrid", "cftree", "cfpop",
            "cfldap", "cfhttp", "cfzip", "cffile", "cfdirectory", "cfregistry", "cflogin",
            "cfstoredproc", "cfqueryparam", "cftransaction", "cflock", "cfthread", "cfscript"
        )

        private val TAG_PATTERN = Pattern.compile(
            """(?:</\s*([a-zA-Z0-9_:\-]+)\s*>)|(?:<([a-zA-Z0-9_:\-]+)((?:[^'">]|"[^"]*"|'[^']*')*?)(\/?>))"""
        )

        private val ATTRIBUTE_PATTERN = Pattern.compile(
            """\b([a-zA-Z0-9_:\-]+)\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)"""
        )

        private val SQL_KEYWORDS = setOf(
            "SELECT", "FROM", "WHERE", "INSERT", "INTO", "UPDATE", "SET", "DELETE",
            "JOIN", "INNER", "LEFT", "RIGHT", "FULL", "OUTER", "CROSS", "ON",
            "GROUP", "BY", "HAVING", "ORDER", "ASC", "DESC", "LIMIT", "OFFSET",
            "UNION", "ALL", "DISTINCT", "AS", "AND", "OR", "NOT", "IN", "IS",
            "NULL", "LIKE", "BETWEEN", "EXISTS", "CASE", "WHEN", "THEN", "ELSE",
            "END", "CREATE", "TABLE", "ALTER", "DROP", "INDEX", "VIEW", "DATABASE",
            "SCHEMA", "VALUES", "EXEC", "EXECUTE", "DECLARE", "BEGIN", "COMMIT",
            "ROLLBACK", "TRANSACTION", "TRUNCATE", "GRANT", "REVOKE", "WITH", "TOP",
            "FETCH", "FIRST", "NEXT", "ROWS", "ONLY", "COUNT", "SUM", "AVG", "MIN", "MAX",
            "COALESCE", "CAST", "CONVERT"
        )
    }

    private data class TagInfo(
        val name: String,
        val rawName: String,
        val range: TextRange,
        val isCustomTag: Boolean = false
    )

    private data class QueryBlock(
        val queryTagRange: TextRange,
        val bodyRange: TextRange,
        val isScript: Boolean = false
    )

    private data class SourceRanges(
        val comments: List<TextRange>,
        val strings: List<TextRange>
    )

    override fun annotate(element: PsiElement, holder: AnnotationHolder)
    {
        val globalSettings = ApplicationManager.getApplication()?.getService(CFMLGlobalSettings::class.java)
        if (globalSettings != null && !globalSettings.state.syntaxAndErrorHighlighting)
        {
            return
        }

        if (element is CFMLPsiFile)
        {
            annotateFile(element, holder)
            return
        }

        val elementType = element.node?.elementType
        if (elementType == TokenType.BAD_CHARACTER || elementType == CFMLTokenTypes.BAD_CHARACTER)
        {
            holder.newAnnotation(HighlightSeverity.ERROR, "Unexpected character: '${element.text}'")
                .range(element.textRange)
                .create()
        }
    }

    private fun annotateFile(file: CFMLPsiFile, holder: AnnotationHolder)
    {
        val text = file.text ?: return
        val sourceRanges = findSourceRanges(file, text)
        val commentRanges = sourceRanges.comments
        val stringRanges = sourceRanges.strings

        // 1. Semantic Syntax Highlighting & Function Error Validation via ModelParser
        val model = CFMLModelParser.parse(text)

        for (func in model.functions)
        {
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                .range(func.nameRange)
                .textAttributes(CFMLSyntaxHighlighter.FUNCTION_DECLARATION)
                .create()

            val seenParams = mutableSetOf<String>()
            for (param in func.parameters)
            {
                val lowerParam = param.name.lowercase()
                if (!seenParams.add(lowerParam))
                {
                    holder.newAnnotation(HighlightSeverity.ERROR, "Duplicate argument '${param.name}' in function '${func.name}'")
                        .range(param.nameRange)
                        .create()
                }
            }
        }

        for (call in model.functionCalls)
        {
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                .range(call.range)
                .textAttributes(CFMLSyntaxHighlighter.FUNCTION_CALL)
                .create()
        }

        // 2. Hash interpolation validation inside variable-processing contexts
        validateHashExpressions(text, commentRanges, stringRanges, holder)

        // 3. Tag Matching and Tag Structural Error Validation
        validateTags(text, commentRanges, stringRanges, holder)

        // 4. Embedded SQL Highlighting & SQL Injection Error Validation for <cfquery>
        validateAndHighlightCfquery(file, text, commentRanges, stringRanges, holder)
    }

    private fun findSourceRanges(file: CFMLPsiFile, text: String): SourceRanges
    {
        val extension = (file.virtualFile?.extension ?: file.name.substringAfterLast('.', "")).lowercase()
        if (extension != "cfm" && extension != "cfml")
        {
            val comments = CFMLModelParser.findCommentRanges(text)
            return SourceRanges(comments, CFMLModelParser.findStringRanges(text, comments))
        }

        val comments = mutableListOf<TextRange>()
        val strings = mutableListOf<TextRange>()
        val lexer = CFMLLexer(true)
        lexer.start(text, 0, text.length, CFMLLexer.STATE_DEFAULT)
        while (lexer.tokenType != null)
        {
            val range = TextRange(lexer.tokenStart, lexer.tokenEnd)
            when (lexer.tokenType)
            {
                CFMLTokenTypes.LINE_COMMENT,
                CFMLTokenTypes.BLOCK_COMMENT,
                CFMLTokenTypes.TAG_COMMENT,
                CFMLTokenTypes.DOC_COMMENT -> comments.add(range)

                CFMLTokenTypes.SINGLE_QUOTED_STRING,
                CFMLTokenTypes.DOUBLE_QUOTED_STRING -> strings.add(range)
            }
            lexer.advance()
        }

        return SourceRanges(comments, strings)
    }

    private fun validateHashExpressions(
        text: String,
        commentRanges: List<TextRange>,
        stringRanges: List<TextRange>,
        holder: AnnotationHolder
    )
    {
        val variableRanges = findVariableProcessingRanges(text, commentRanges, stringRanges)

        for (range in variableRanges)
        {
            validateSegmentHashes(text, range, commentRanges, holder)
        }
    }

    private fun findPairedOptionalTagOpenOffsets(
        text: String,
        commentRanges: List<TextRange>,
        stringRanges: List<TextRange>
    ): Set<Int>
    {
        val openOffsets = mutableMapOf<String, ArrayDeque<Int>>()
        val pairedOpenOffsets = mutableSetOf<Int>()
        val matcher = TAG_PATTERN.matcher(text)

        while (matcher.find())
        {
            val start = matcher.start()
            if (CFMLModelParser.isInsideRanges(start, commentRanges) || CFMLModelParser.isInsideRanges(start, stringRanges))
            {
                continue
            }

            val closingTagName = matcher.group(1)?.lowercase()
            val openingTagName = matcher.group(2)?.lowercase()
            if (closingTagName != null && closingTagName in OPTIONAL_CLOSE_TAGS)
            {
                openOffsets[closingTagName]?.takeIf { it.isNotEmpty() }?.let { offsets ->
                    pairedOpenOffsets.add(offsets.removeLast())
                }
            }
            else if (openingTagName != null && openingTagName in OPTIONAL_CLOSE_TAGS && matcher.group(4) != "/>")
            {
                openOffsets.getOrPut(openingTagName) { ArrayDeque() }.addLast(start)
            }
        }

        return pairedOpenOffsets
    }

    private fun findVariableProcessingRanges(
        text: String,
        commentRanges: List<TextRange>,
        stringRanges: List<TextRange>
    ): List<TextRange>
    {
        val ranges = mutableListOf<TextRange>()
        val pairedOptionalTagOpenOffsets = findPairedOptionalTagOpenOffsets(text, commentRanges, stringRanges)
        val tagStack = ArrayDeque<Pair<String, Int>>() // Pair(tagName, bodyStartOffset)
        val matcher = TAG_PATTERN.matcher(text)

        var isScriptFile = !text.contains("<cf", ignoreCase = true) && !text.contains("<html", ignoreCase = true)

        if (isScriptFile)
        {
            // Entire file is script
            return listOf(TextRange(0, text.length))
        }

        while (matcher.find())
        {
            val start = matcher.start()
            val end = matcher.end()

            if (CFMLModelParser.isInsideRanges(start, commentRanges) || CFMLModelParser.isInsideRanges(start, stringRanges))
            {
                continue
            }

            val closingTagName = matcher.group(1)
            val openingTagName = matcher.group(2)

            if (closingTagName != null)
            {
                val tagName = closingTagName.lowercase()
                if (tagStack.isNotEmpty())
                {
                    val last = tagStack.last()
                    if (last.first.equals(tagName, ignoreCase = true))
                    {
                        tagStack.removeLast()
                        if (VARIABLE_PROCESSING_BODY_TAGS.contains(tagName))
                        {
                            if (start > last.second)
                            {
                                ranges.add(TextRange(last.second, start))
                            }
                        }
                    }
                    else
                    {
                        val matchIndex = tagStack.indexOfLast { it.first.equals(tagName, ignoreCase = true) }
                        if (matchIndex != -1)
                        {
                            val matched = tagStack[matchIndex]
                            while (tagStack.size > matchIndex)
                            {
                                tagStack.removeLast()
                            }
                            if (VARIABLE_PROCESSING_BODY_TAGS.contains(tagName))
                            {
                                if (start > matched.second)
                                {
                                    ranges.add(TextRange(matched.second, start))
                                }
                            }
                        }
                    }
                }
            }
            else if (openingTagName != null)
            {
                val tagName = openingTagName.lowercase()
                val closingSlash = matcher.group(4) ?: ""
                val isSelfClosing = closingSlash == "/>" || VOID_TAGS.contains(tagName) ||
                    (tagName in OPTIONAL_CLOSE_TAGS && start !in pairedOptionalTagOpenOffsets)

                // Attributes of tags (e.g. <cfset x = "#val#">, <a href="#url#">) always process variables/hashes
                ranges.add(TextRange(start, end))

                if (!isSelfClosing)
                {
                    tagStack.addLast(Pair(tagName, end))
                }
            }
        }

        return ranges
    }

    private fun validateSegmentHashes(
        text: String,
        range: TextRange,
        commentRanges: List<TextRange>,
        holder: AnnotationHolder
    )
    {
        var i = range.startOffset
        val end = range.endOffset
        var hashStart = -1

        while (i < end)
        {
            val commentEnd = CFMLModelParser.getCommentEndIfInside(i, commentRanges)
            if (commentEnd > i)
            {
                i = commentEnd
                continue
            }

            val c = text[i]
            if (c == '#')
            {
                if (i + 1 < end && text[i + 1] == '#')
                {
                    i += 2
                    continue
                }
                if (hashStart == -1)
                {
                    hashStart = i
                }
                else
                {
                    hashStart = -1
                }
            }
            i++
        }

        if (hashStart != -1)
        {
            val errorRange = TextRange(hashStart, end)
            holder.newAnnotation(HighlightSeverity.ERROR, "Unclosed hash expression")
                .range(errorRange)
                .create()
        }
    }

    private fun validateTags(
        text: String,
        commentRanges: List<TextRange>,
        stringRanges: List<TextRange>,
        holder: AnnotationHolder
    )
    {
        val pairedOptionalTagOpenOffsets = findPairedOptionalTagOpenOffsets(text, commentRanges, stringRanges)
        val tagStack = ArrayDeque<TagInfo>()
        val matcher = TAG_PATTERN.matcher(text)

        while (matcher.find())
        {
            val start = matcher.start()
            val end = matcher.end()

            if (CFMLModelParser.isInsideRanges(start, commentRanges) || CFMLModelParser.isInsideRanges(start, stringRanges))
            {
                continue
            }

            val closingTagName = matcher.group(1)
            val openingTagName = matcher.group(2)
            val tagRange = TextRange(start, end)

            if (closingTagName != null)
            {
                val rawName = closingTagName
                val tagName = rawName.lowercase()
                if (!tagName.startsWith("cf") && !tagName.contains(":"))
                {
                    continue
                }

                val isCustomTag = tagName.startsWith("cf_")

                if (tagStack.isEmpty())
                {
                    if (!isCustomTag)
                    {
                        holder.newAnnotation(HighlightSeverity.ERROR, "Unmatched closing tag '</$rawName>'")
                            .range(tagRange)
                            .create()
                    }
                }
                else if (tagStack.last().name.equals(tagName, ignoreCase = true))
                {
                    tagStack.removeLast()
                }
                else
                {
                    val matchIndex = tagStack.indexOfLast { it.name.equals(tagName, ignoreCase = true) }
                    if (matchIndex != -1)
                    {
                        while (tagStack.size > matchIndex + 1)
                        {
                            val unclosed = tagStack.removeLast()
                            if (!unclosed.isCustomTag)
                            {
                                holder.newAnnotation(HighlightSeverity.ERROR, "Unclosed tag '<${unclosed.rawName}>'")
                                    .range(unclosed.range)
                                    .create()
                            }
                        }
                        tagStack.removeLast()
                    }
                    else
                    {
                        // Check if previous tags on stack are custom tags that weren't closed
                        // If we can pop preceding custom tags and find a match for this closing tag, pop them without error
                        var foundMatchingAncestor = false
                        // Check if all intervening tags between current and a matching ancestor are custom tags
                        val potentialIndex = tagStack.indexOfLast { it.name.equals(tagName, ignoreCase = true) }
                        if (potentialIndex != -1 && (potentialIndex + 1 until tagStack.size).all { tagStack[it].isCustomTag })
                        {
                            while (tagStack.size > potentialIndex)
                            {
                                tagStack.removeLast()
                            }
                            foundMatchingAncestor = true
                        }

                        if (!foundMatchingAncestor)
                        {
                            if (!isCustomTag)
                            {
                                val expected = tagStack.last().rawName
                                holder.newAnnotation(HighlightSeverity.ERROR, "Mismatched closing tag '</$rawName>', expected '</$expected>'")
                                    .range(tagRange)
                                    .create()
                            }
                        }
                    }
                }
            }
            else if (openingTagName != null)
            {
                val rawName = openingTagName
                val tagName = rawName.lowercase()
                if (!tagName.startsWith("cf") && !tagName.contains(":"))
                {
                    continue
                }

                val isCustomTag = tagName.startsWith("cf_")
                val attributes = matcher.group(3) ?: ""
                val closingSlash = matcher.group(4) ?: ""
                val isSelfClosing = closingSlash == "/>" || VOID_TAGS.contains(tagName) ||
                    (tagName in OPTIONAL_CLOSE_TAGS && start !in pairedOptionalTagOpenOffsets)

                // Check context constraints
                when (tagName)
                {
                    "cfelse", "cfelseif" ->
                    {
                        if (tagStack.none { it.name == "cfif" })
                        {
                            holder.newAnnotation(HighlightSeverity.ERROR, "'<$rawName>' must be inside a '<cfif>' tag")
                                .range(tagRange)
                                .create()
                        }
                    }
                    "cfcatch" ->
                    {
                        if (tagStack.none { it.name == "cftry" })
                        {
                            holder.newAnnotation(HighlightSeverity.ERROR, "'<cfcatch>' must be inside a '<cftry>' tag")
                                .range(tagRange)
                                .create()
                        }
                    }
                    "cfcase", "cfdefaultcase" ->
                    {
                        if (tagStack.none { it.name == "cfswitch" })
                        {
                            holder.newAnnotation(HighlightSeverity.ERROR, "'<$rawName>' must be inside a '<cfswitch>' tag")
                                .range(tagRange)
                                .create()
                        }
                    }
                    "cfargument" ->
                    {
                        if (tagStack.none { it.name == "cffunction" })
                        {
                            holder.newAnnotation(HighlightSeverity.ERROR, "'<cfargument>' must be inside a '<cffunction>' tag")
                                .range(tagRange)
                                .create()
                        }
                    }
                }

                // Check required attributes
                if (tagName == "cffunction" || tagName == "cfargument" || tagName == "cfparam")
                {
                    val hasName = attributes.contains(Regex("""\bname\s*=""", RegexOption.IGNORE_CASE))
                    if (!hasName)
                    {
                        holder.newAnnotation(HighlightSeverity.ERROR, "Tag '<$rawName>' requires a 'name' attribute")
                            .range(tagRange)
                            .create()
                    }
                }

                // Check duplicate attributes
                if (!EXPRESSION_TAGS.contains(tagName))
                {
                    val attrMatcher = ATTRIBUTE_PATTERN.matcher(attributes)
                    val seenAttrs = mutableSetOf<String>()
                    while (attrMatcher.find())
                    {
                        val attrName = attrMatcher.group(1).lowercase()
                        if (!seenAttrs.add(attrName))
                        {
                            val attrOffset = matcher.start(3) + attrMatcher.start()
                            val attrRange = TextRange(attrOffset, attrOffset + attrMatcher.group(1).length)
                            holder.newAnnotation(HighlightSeverity.WARNING, "Duplicate attribute '${attrMatcher.group(1)}'")
                                .range(attrRange)
                                .create()
                        }
                    }
                }

                if (!isSelfClosing)
                {
                    tagStack.addLast(TagInfo(tagName, rawName, tagRange, isCustomTag))
                }
            }
        }

        // Any remaining unclosed tags
        for (unclosed in tagStack)
        {
            if (!unclosed.isCustomTag)
            {
                holder.newAnnotation(HighlightSeverity.ERROR, "Unclosed tag '<${unclosed.rawName}>'")
                    .range(unclosed.range)
                    .create()
            }
        }
    }

    private fun validateAndHighlightCfquery(
        file: CFMLPsiFile,
        text: String,
        commentRanges: List<TextRange>,
        stringRanges: List<TextRange>,
        holder: AnnotationHolder
    )
    {
        val queryBlocks = findQueryBlocks(text, commentRanges, stringRanges)

        for (block in queryBlocks)
        {
            val bodyRange = block.bodyRange
            val bodyStart = bodyRange.startOffset
            val bodyEnd = bodyRange.endOffset
            if (bodyEnd <= bodyStart)
            {
                continue
            }

            // Check if SQL injection warning is suppressed for this query block or file
            val isIgnored = isSqlInjectionIgnored(text, block, commentRanges)

            val nestedTagMatcher = TAG_PATTERN.matcher(text)
            nestedTagMatcher.region(bodyStart, bodyEnd)

            val tagMarkupRanges = mutableListOf<TextRange>()
            val paramTagRanges = mutableListOf<TextRange>()
            val outputTagRanges = mutableListOf<TextRange>()

            while (nestedTagMatcher.find())
            {
                val tStart = nestedTagMatcher.start()
                val tEnd = nestedTagMatcher.end()
                if (CFMLModelParser.isInsideRanges(tStart, commentRanges))
                {
                    continue
                }

                val tagRange = TextRange(tStart, tEnd)
                tagMarkupRanges.add(tagRange)

                val closing = nestedTagMatcher.group(1)?.lowercase()
                val opening = nestedTagMatcher.group(2)?.lowercase()

                if (closing == "cfoutput" || opening == "cfoutput")
                {
                    outputTagRanges.add(tagRange)
                    if (!isIgnored)
                    {
                        holder.newAnnotation(HighlightSeverity.ERROR, "SQL Injection Possible")
                            .range(tagRange)
                            .withFix(ConvertToCfqueryparamQuickFix(tagRange))
                            .withFix(IgnoreSqlInjectionQuickFix(block.queryTagRange.startOffset))
                            .create()
                    }
                }
                else if (opening == "cfqueryparam")
                {
                    paramTagRanges.add(tagRange)
                }
            }

            // Check for variable interpolation hashes (#...#) in the query body
            var i = bodyStart
            while (i < bodyEnd)
            {
                val commentEnd = CFMLModelParser.getCommentEndIfInside(i, commentRanges)
                if (commentEnd > i)
                {
                    i = commentEnd
                    continue
                }

                val paramRange = paramTagRanges.firstOrNull { it.startOffset <= i && i < it.endOffset }
                if (paramRange != null)
                {
                    i = maxOf(i + 1, paramRange.endOffset)
                    continue
                }

                val otherTagRange = tagMarkupRanges.firstOrNull { it.startOffset <= i && i < it.endOffset && !outputTagRanges.contains(it) }
                if (otherTagRange != null)
                {
                    i = maxOf(i + 1, otherTagRange.endOffset)
                    continue
                }

                val c = text[i]
                if (c == '#')
                {
                    if (i + 1 < bodyEnd && text[i + 1] == '#')
                    {
                        i += 2
                        continue
                    }

                    var hashEnd = -1
                    var j = i + 1
                    while (j < bodyEnd)
                    {
                        val cEnd = CFMLModelParser.getCommentEndIfInside(j, commentRanges)
                        if (cEnd > j)
                        {
                            j = cEnd
                            continue
                        }
                        if (text[j] == '#')
                        {
                            if (j + 1 < bodyEnd && text[j + 1] == '#')
                            {
                                j += 2
                                continue
                            }
                            hashEnd = j
                            break
                        }
                        j++
                    }

                    if (hashEnd != -1)
                    {
                        val hashExprRange = TextRange(i, hashEnd + 1)
                        if (!isIgnored)
                        {
                            holder.newAnnotation(HighlightSeverity.ERROR, "SQL Injection Possible")
                                .range(hashExprRange)
                                .withFix(ConvertToCfqueryparamQuickFix(hashExprRange))
                                .withFix(IgnoreSqlInjectionQuickFix(block.queryTagRange.startOffset))
                                .create()
                        }
                        i = hashEnd + 1
                    }
                    else
                    {
                        val hashExprRange = TextRange(i, bodyEnd)
                        if (!isIgnored)
                        {
                            holder.newAnnotation(HighlightSeverity.ERROR, "SQL Injection Possible")
                                .range(hashExprRange)
                                .withFix(ConvertToCfqueryparamQuickFix(hashExprRange))
                                .withFix(IgnoreSqlInjectionQuickFix(block.queryTagRange.startOffset))
                                .create()
                        }
                        break
                    }
                }
                else
                {
                    i++
                }
            }

            // Highlight SQL segments using embedded SQL lexer
            val nonSqlRanges = mutableListOf<TextRange>()
            for (cr in commentRanges)
            {
                val cText = text.substring(cr.startOffset, minOf(cr.endOffset, text.length))
                if (cText.startsWith("<!--"))
                {
                    val intersection = bodyRange.intersection(cr)
                    if (intersection != null && !intersection.isEmpty)
                    {
                        nonSqlRanges.add(intersection)
                    }
                }
            }
            for (tr in tagMarkupRanges)
            {
                val intersection = bodyRange.intersection(tr)
                if (intersection != null && !intersection.isEmpty)
                {
                    nonSqlRanges.add(intersection)
                }
            }

            val sortedNonSql = nonSqlRanges.sortedBy { it.startOffset }
            val mergedNonSql = mutableListOf<TextRange>()
            for (r in sortedNonSql)
            {
                if (mergedNonSql.isEmpty())
                {
                    mergedNonSql.add(r)
                }
                else
                {
                    val last = mergedNonSql.last()
                    if (r.startOffset <= last.endOffset)
                    {
                        mergedNonSql[mergedNonSql.size - 1] = TextRange(last.startOffset, maxOf(last.endOffset, r.endOffset))
                    }
                    else
                    {
                        mergedNonSql.add(r)
                    }
                }
            }

            var curr = bodyStart
            for (nonSql in mergedNonSql)
            {
                if (nonSql.startOffset > curr)
                {
                    val seg = text.substring(curr, nonSql.startOffset)
                    if (seg.isNotBlank())
                    {
                        highlightSqlSegment(file, seg, curr, holder)
                    }
                }
                curr = maxOf(curr, nonSql.endOffset)
            }
            if (curr < bodyEnd)
            {
                val seg = text.substring(curr, bodyEnd)
                if (seg.isNotBlank())
                {
                    highlightSqlSegment(file, seg, curr, holder)
                }
            }
        }
    }

    private fun isSqlInjectionIgnored(
        text: String,
        block: QueryBlock,
        commentRanges: List<TextRange>
    ): Boolean
    {
        val blockExtendedStart = maxOf(0, text.lastIndexOf('\n', (block.queryTagRange.startOffset - 1).coerceAtLeast(0)).let { if (it == -1) 0 else it })
        val relevantComments = commentRanges.filter {
            (it.startOffset in blockExtendedStart..block.bodyRange.endOffset) ||
            (it.endOffset in blockExtendedStart..block.bodyRange.endOffset)
        }
        for (cr in relevantComments)
        {
            val commentContent = text.substring(cr.startOffset, minOf(cr.endOffset, text.length)).lowercase()
            if (commentContent.contains("ignore:sql-injection") ||
                commentContent.contains("ignore:sql_injection") ||
                commentContent.contains("ignore-sql-injection") ||
                commentContent.contains("ignore_sql_injection") ||
                commentContent.contains("@ignore:sql_injection") ||
                commentContent.contains("@ignore:sql-injection"))
            {
                return true
            }
        }
        return false
    }

    private fun findQueryBlocks(
        text: String,
        commentRanges: List<TextRange>,
        stringRanges: List<TextRange>
    ): List<QueryBlock>
    {
        val blocks = mutableListOf<QueryBlock>()
        val matcher = TAG_PATTERN.matcher(text)
        val queryStack = ArrayDeque<Pair<TextRange, Int>>() // Pair(queryOpenTagRange, bodyStart)

        while (matcher.find())
        {
            val start = matcher.start()
            val end = matcher.end()

            if (CFMLModelParser.isInsideRanges(start, commentRanges) || CFMLModelParser.isInsideRanges(start, stringRanges))
            {
                continue
            }

            val closingTagName = matcher.group(1)?.lowercase()
            val openingTagName = matcher.group(2)?.lowercase()
            val closingSlash = matcher.group(4) ?: ""

            if (closingTagName == "cfquery")
            {
                if (queryStack.isNotEmpty())
                {
                    val (tagRange, bodyStart) = queryStack.removeLast()
                    if (start > bodyStart)
                    {
                        blocks.add(QueryBlock(tagRange, TextRange(bodyStart, start), isScript = false))
                    }
                }
            }
            else if (openingTagName == "cfquery")
            {
                if (closingSlash != "/>")
                {
                    queryStack.addLast(Pair(TextRange(start, end), end))
                }
            }
        }

        while (queryStack.isNotEmpty())
        {
            val (tagRange, bodyStart) = queryStack.removeLast()
            if (text.length > bodyStart)
            {
                blocks.add(QueryBlock(tagRange, TextRange(bodyStart, text.length), isScript = false))
            }
        }

        // Also extract queryExecute(...) SQL blocks
        extractQueryExecuteBlocks(text, commentRanges, stringRanges, blocks)

        return blocks
    }

    private fun extractQueryExecuteBlocks(
        text: String,
        commentRanges: List<TextRange>,
        stringRanges: List<TextRange>,
        blocks: MutableList<QueryBlock>
    )
    {
        val callPattern = Pattern.compile("""\b(queryExecute)\s*\(""", Pattern.CASE_INSENSITIVE)
        val matcher = callPattern.matcher(text)

        while (matcher.find())
        {
            val callStart = matcher.start(1)
            val callEnd = matcher.end(1)
            val parenStart = matcher.end() - 1 // '(' index

            if (CFMLModelParser.isInsideRanges(callStart, commentRanges) || CFMLModelParser.isInsideRanges(callStart, stringRanges))
            {
                continue
            }

            // Find matching closing parenthesis of queryExecute(...)
            val argsCloseParen = findMatchingParen(text, parenStart, commentRanges) ?: continue

            // Split arguments inside ( ... )
            val rawArgs = splitArguments(text, parenStart + 1, argsCloseParen, commentRanges)
            if (rawArgs.isEmpty())
            {
                continue
            }

            // Check if there's a named argument "sql" (e.g. sql = "...", sql: "...")
            var sqlArgRange: TextRange? = null
            for (arg in rawArgs)
            {
                val trimmedArg = text.substring(arg.startOffset, arg.endOffset).trimStart()
                val namedMatcher = Pattern.compile("""^sql\s*[:=]\s*""", Pattern.CASE_INSENSITIVE).matcher(trimmedArg)
                if (namedMatcher.find())
                {
                    val prefixLen = text.substring(arg.startOffset, arg.endOffset).indexOf(trimmedArg) + namedMatcher.end()
                    val valueStart = arg.startOffset + prefixLen
                    sqlArgRange = TextRange(valueStart, arg.endOffset)
                    break
                }
            }

            // If no named "sql" argument was found, the first argument is positional SQL
            if (sqlArgRange == null)
            {
                sqlArgRange = rawArgs[0]
            }

            // Extract the string content inside quotes if the SQL argument is a string literal
            val argText = text.substring(sqlArgRange.startOffset, sqlArgRange.endOffset).trim()
            val startInOriginal = text.indexOf(argText, sqlArgRange.startOffset)
            if (startInOriginal != -1 && argText.length >= 2)
            {
                val firstChar = argText.first()
                val lastChar = argText.last()
                if ((firstChar == '"' && lastChar == '"') || (firstChar == '\'' && lastChar == '\''))
                {
                    val bodyStart = startInOriginal + 1
                    val bodyEnd = startInOriginal + argText.length - 1
                    blocks.add(
                        QueryBlock(
                            queryTagRange = TextRange(callStart, callEnd),
                            bodyRange = TextRange(bodyStart, bodyEnd),
                            isScript = true
                        )
                    )
                }
            }
        }
    }

    private fun findMatchingParen(text: String, openParenIndex: Int, commentRanges: List<TextRange>): Int?
    {
        var depth = 0
        var i = openParenIndex
        val len = text.length

        while (i < len)
        {
            val commentEnd = CFMLModelParser.getCommentEndIfInside(i, commentRanges)
            if (commentEnd > i)
            {
                i = commentEnd
                continue
            }

            val c = text[i]
            if (c == '"' || c == '\'')
            {
                val quote = c
                i++
                while (i < len)
                {
                    if (text[i] == quote)
                    {
                        if (i + 1 < len && text[i + 1] == quote)
                        {
                            i += 2
                            continue
                        }
                        i++
                        break
                    }
                    i++
                }
                continue
            }

            if (c == '(')
            {
                depth++
            }
            else if (c == ')')
            {
                depth--
                if (depth == 0)
                {
                    return i
                }
            }
            i++
        }
        return null
    }

    private fun splitArguments(text: String, startOffset: Int, endOffset: Int, commentRanges: List<TextRange>): List<TextRange>
    {
        val args = mutableListOf<TextRange>()
        var i = startOffset
        var argStart = startOffset
        var parenDepth = 0
        var bracketDepth = 0
        var braceDepth = 0

        while (i < endOffset)
        {
            val commentEnd = CFMLModelParser.getCommentEndIfInside(i, commentRanges)
            if (commentEnd > i)
            {
                i = commentEnd
                continue
            }

            val c = text[i]
            if (c == '"' || c == '\'')
            {
                val quote = c
                i++
                while (i < endOffset)
                {
                    if (text[i] == quote)
                    {
                        if (i + 1 < endOffset && text[i + 1] == quote)
                        {
                            i += 2
                            continue
                        }
                        i++
                        break
                    }
                    i++
                }
                continue
            }

            when (c)
            {
                '(' -> parenDepth++
                ')' -> parenDepth--
                '[' -> bracketDepth++
                ']' -> bracketDepth--
                '{' -> braceDepth++
                '}' -> braceDepth--
                ',' ->
                {
                    if (parenDepth == 0 && bracketDepth == 0 && braceDepth == 0)
                    {
                        args.add(TextRange(argStart, i))
                        argStart = i + 1
                    }
                }
            }
            i++
        }

        if (argStart < endOffset)
        {
            val remaining = text.substring(argStart, endOffset)
            if (remaining.isNotBlank())
            {
                args.add(TextRange(argStart, endOffset))
            }
        }

        return args
    }

    private fun highlightSqlSegment(
        file: CFMLPsiFile,
        segText: String,
        segStart: Int,
        holder: AnnotationHolder
    )
    {
        val project = file.project
        val virtualFile = file.virtualFile ?: file.originalFile.virtualFile
        val sqlHighlighter = getSqlHighlighter(project, virtualFile)

        if (sqlHighlighter != null)
        {
            try
            {
                val lexer = sqlHighlighter.highlightingLexer
                lexer.start(segText, 0, segText.length)
                while (lexer.tokenType != null)
                {
                    val tokenType = lexer.tokenType
                    val tokenStart = segStart + lexer.tokenStart
                    val tokenEnd = segStart + lexer.tokenEnd
                    val attributes = sqlHighlighter.getTokenHighlights(tokenType)
                    for (attr in attributes)
                    {
                        holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                            .range(TextRange(tokenStart, tokenEnd))
                            .textAttributes(attr)
                            .create()
                    }
                    lexer.advance()
                }
                return
            }
            catch (_: Exception)
            {
            }
        }

        highlightSqlFallback(segText, segStart, holder)
    }

    private fun getSqlHighlighter(project: Project, virtualFile: VirtualFile?): SyntaxHighlighter?
    {
        val sqlLanguage = Language.findLanguageByID("GenericSQL")
            ?: Language.findLanguageByID("SQL")
            ?: Language.findLanguageByID("MySQL")
            ?: Language.findLanguageByID("PostgreSQL")
            ?: Language.findLanguageByID("Oracle")
            ?: Language.findLanguageByID("SQLite")
        return sqlLanguage?.let { SyntaxHighlighterFactory.getSyntaxHighlighter(it, project, virtualFile) }
    }

    private fun highlightSqlFallback(segText: String, segStart: Int, holder: AnnotationHolder)
    {
        var idx = 0
        val len = segText.length
        while (idx < len)
        {
            val ch = segText[idx]
            if (ch.isWhitespace())
            {
                idx++
                continue
            }
            if (ch == '-' && idx + 1 < len && segText[idx + 1] == '-')
            {
                val lineEnd = segText.indexOf('\n', idx).let { if (it == -1) len else it }
                holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                    .range(TextRange(segStart + idx, segStart + lineEnd))
                    .textAttributes(CFMLSyntaxHighlighter.LINE_COMMENT)
                    .create()
                idx = lineEnd
                continue
            }
            if (ch == '/' && idx + 1 < len && segText[idx + 1] == '*')
            {
                val commentEnd = segText.indexOf("*/", idx + 2).let { if (it == -1) len else it + 2 }
                holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                    .range(TextRange(segStart + idx, segStart + commentEnd))
                    .textAttributes(CFMLSyntaxHighlighter.BLOCK_COMMENT)
                    .create()
                idx = commentEnd
                continue
            }
            if (ch == '\'' || ch == '"')
            {
                val quote = ch
                var sEnd = idx + 1
                while (sEnd < len)
                {
                    if (segText[sEnd] == quote)
                    {
                        if (sEnd + 1 < len && segText[sEnd + 1] == quote)
                        {
                            sEnd += 2
                            continue
                        }
                        sEnd++
                        break
                    }
                    sEnd++
                }
                holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                    .range(TextRange(segStart + idx, segStart + sEnd))
                    .textAttributes(CFMLSyntaxHighlighter.STRING)
                    .create()
                idx = sEnd
                continue
            }
            if (ch.isDigit())
            {
                var numEnd = idx + 1
                while (numEnd < len && (segText[numEnd].isDigit() || segText[numEnd] == '.'))
                {
                    numEnd++
                }
                holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                    .range(TextRange(segStart + idx, segStart + numEnd))
                    .textAttributes(CFMLSyntaxHighlighter.NUMBER)
                    .create()
                idx = numEnd
                continue
            }
            if (ch.isLetter() || ch == '_')
            {
                var idEnd = idx + 1
                while (idEnd < len && (segText[idEnd].isLetterOrDigit() || segText[idEnd] == '_'))
                {
                    idEnd++
                }
                val word = segText.substring(idx, idEnd)
                if (SQL_KEYWORDS.contains(word.uppercase()))
                {
                    holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                        .range(TextRange(segStart + idx, segStart + idEnd))
                        .textAttributes(CFMLSyntaxHighlighter.KEYWORD)
                        .create()
                }
                idx = idEnd
                continue
            }
            idx++
        }
    }
}

class ConvertToCfqueryparamQuickFix(private val targetRange: TextRange) : IntentionAction
{
    override fun getText(): @IntentionName String = "Convert to <cfqueryparam>"

    override fun getFamilyName(): @IntentionFamilyName String = "Convert to <cfqueryparam>"

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = true

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?)
    {
        val document = editor?.document ?: file?.viewProvider?.document ?: return
        val text = document.text
        if (targetRange.startOffset < 0 || targetRange.endOffset > text.length || targetRange.startOffset >= targetRange.endOffset)
        {
            return
        }

        var start = targetRange.startOffset
        var end = targetRange.endOffset
        val rawSnippet = text.substring(start, end).trim()

        // Check if surrounded by quotes (e.g. '#var#' or "#var#")
        if (start > 0 && end < text.length)
        {
            val prevChar = text[start - 1]
            val nextChar = text[end]
            if ((prevChar == '\'' && nextChar == '\'') || (prevChar == '"' && nextChar == '"'))
            {
                start -= 1
                end += 1
            }
        }

        val snippet = text.substring(start, end).trim()
        val replacement = if (snippet.startsWith("<cfoutput", ignoreCase = true) || snippet.startsWith("</cfoutput", ignoreCase = true))
        {
            // If it's a <cfoutput> tag, extract inner expression or replace with cfqueryparam
            val innerHashMatch = Regex("""#([^#]+)#""").find(snippet)
            if (innerHashMatch != null)
            {
                """<cfqueryparam value="#${innerHashMatch.groupValues[1]}#">"""
            }
            else
            {
                """<cfqueryparam value="">"""
            }
        }
        else
        {
            var expr = snippet
            if ((expr.startsWith("'") && expr.endsWith("'")) || (expr.startsWith("\"") && expr.endsWith("\"")))
            {
                expr = expr.substring(1, expr.length - 1).trim()
            }
            if (!expr.startsWith("#"))
            {
                expr = "#$expr"
            }
            if (!expr.endsWith("#"))
            {
                expr = "$expr#"
            }
            """<cfqueryparam value="$expr">"""
        }

        document.replaceString(start, end, replacement)
    }

    override fun startInWriteAction(): Boolean = true
}

class IgnoreSqlInjectionQuickFix(private val queryStartOffset: Int) : IntentionAction
{
    override fun getText(): @IntentionName String = "Ignore SQL injection warning"

    override fun getFamilyName(): @IntentionFamilyName String = "Ignore SQL injection warning"

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = true

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?)
    {
        val document = editor?.document ?: file?.viewProvider?.document ?: return
        val text = document.text
        val insertOffset = if (queryStartOffset in 0..text.length)
        {
            // Find line start of queryStartOffset
            val lineStart = text.lastIndexOf('\n', queryStartOffset - 1).let { if (it == -1) 0 else it + 1 }
            lineStart
        }
        else
        {
            0
        }

        // Determine indent
        var i = insertOffset
        val indentBuilder = StringBuilder()
        while (i < text.length && (text[i] == ' ' || text[i] == '\t'))
        {
            indentBuilder.append(text[i])
            i++
        }
        val indent = indentBuilder.toString()

        // Check if script context or pure script file vs tag context
        val isScriptContext = !text.contains("<cf", ignoreCase = true) ||
                text.substring(0, minOf(queryStartOffset, text.length)).contains("<cfscript", ignoreCase = true)
        val suppressionComment = if (isScriptContext)
        {
            "$indent// ignore:sql-injection\n"
        }
        else
        {
            "$indent<!--- ignore:sql-injection --->\n"
        }
        document.insertString(insertOffset, suppressionComment)
    }

    override fun startInWriteAction(): Boolean = true
}
