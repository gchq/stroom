<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="urn:example:fileaudit" exclude-result-prefixes="stroom xs mcp">
  <xsl:template match="audit">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="entry" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:variable name="op" select="(op)[normalize-space(.)]"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <xsl:choose>
      <xsl:when test="$op = 'read'">
        <xsl:apply-templates select="." mode="event_type_read"/>
      </xsl:when>
      <xsl:when test="$op = 'delete'">
        <xsl:apply-templates select="." mode="event_type_delete"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('op=', string(($op)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Rule 'read': records where op = read. Writes a View event (TypeId View-File) from op, path. -->
  <xsl:template match="node()" mode="event_type_read">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>View-File</TypeId>
        <Description>A file on the share was read</Description>
        <xsl:if test="(path)[normalize-space(.)] or (op)[normalize-space(.)]">
          <View>
            <xsl:apply-templates select="." mode="file"/>
            <xsl:sequence select="mcp:data('op', op)"/>
          </View>
        </xsl:if>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'delete': records where op = delete. Writes a Delete event (TypeId Delete-File) from op, path. -->
  <xsl:template match="node()" mode="event_type_delete">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Delete-File</TypeId>
        <Description>A file on the share was deleted</Description>
        <xsl:if test="(path)[normalize-space(.)] or (op)[normalize-space(.)]">
          <Delete>
            <xsl:apply-templates select="." mode="file"/>
            <xsl:sequence select="mcp:data('op', op)"/>
          </Delete>
        </xsl:if>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'read', 'delete' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="(when)[normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (when)[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssXXX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'read', 'delete' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>File Server</Name>
        <Environment>Eval</Environment>
      </System>
      <Generator>fileaudit</Generator>
      <xsl:if test="(machine)[normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="(machine)[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:if test="(account)[normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(account)[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- file: shared by the rules 'read', 'delete' -->
  <xsl:template match="node()" mode="file">
    <xsl:if test="(path)[normalize-space(.)]">
      <File>
        <Path>
          <xsl:value-of select="(path)[1]"/>
        </Path>
      </File>
    </xsl:if>
  </xsl:template>
  <xsl:function name="mcp:data" as="element()?">
    <!-- A Data entry, Name and Value, when the value is present (not blank) -->
    <xsl:param name="name" as="xs:string"/>
    <xsl:param name="value" as="item()*"/>
    <xsl:if test="exists($value[normalize-space(.)])">
      <Data Name="{$name}" Value="{$value[1]}"/>
    </xsl:if>
  </xsl:function>
</xsl:stylesheet>
