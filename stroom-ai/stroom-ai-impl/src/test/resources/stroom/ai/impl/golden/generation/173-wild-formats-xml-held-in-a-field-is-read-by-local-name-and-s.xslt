<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="http://www.w3.org/2013/XSL/json" exclude-result-prefixes="stroom xs mcp">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:function name="mcp:parse-xml" as="node()?">
    <xsl:param name="text" as="item()*"/>
    <xsl:variable name="xml" select="string(($text)[1])"/>
    <xsl:if test="starts-with(normalize-space($xml), '&lt;')">
      <xsl:try>
        <xsl:sequence select="parse-xml($xml)"/>
        <xsl:catch>
          <xsl:try>
            <xsl:sequence select="parse-xml-fragment($xml)"/>
            <xsl:catch/>
          </xsl:try>
        </xsl:catch>
      </xsl:try>
    </xsl:if>
  </xsl:function>
  <xsl:template match="/">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="/map/map" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:apply-templates select="." mode="event_type_login"/>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('payload', 'time'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
      <xsl:variable name="mcp_record" select="."/>
      <xsl:variable name="mcp_read" as="xs:string*" select="('payload//User', 'time')"/>
      <xsl:for-each select="*[normalize-space(@key) = ('payload')]/descendant-or-self::*[not(*)][normalize-space(.)]">
        <xsl:variable name="mcp_path" select="replace(string-join(for $k in ancestor-or-self::*[@key][. &gt;&gt; $mcp_record]/normalize-space(@key) return if ($k = '' or contains($k, '.') or contains($k, '/') or starts-with($k, '[') or contains($k, &quot;['&quot;)) then concat(&quot;['&quot;, replace($k, &quot;'&quot;, &quot;''&quot;), &quot;']&quot;) else concat('.', $k), ''), '^\.', '')"/>
        <xsl:choose>
          <xsl:when test="$mcp_path = ('payload') and exists(mcp:parse-xml(.))">
            <!-- XML held as text: not checked -->
          </xsl:when>
          <xsl:otherwise>
            <xsl:if test="not(some $read in $mcp_read satisfies ($mcp_path = $read or starts-with($mcp_path, concat($read, '.')) or starts-with($mcp_path, concat($read, '['''))))">
              <xsl:variable name="mcp_unread" select="concat('mcp-unread:', $mcp_path)"/>
              <xsl:if test="not(string(stroom:get($mcp_unread)))">
                <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
                <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', $mcp_path, ' (map it, or list it in ignored_fields to leave it out)'))"/>
              </xsl:if>
            </xsl:if>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'login': every record. Writes an Authenticate event (TypeId x) from payload//User. -->
  <xsl:template match="node()" mode="event_type_login">
    <Event>
      <xsl:if test="*[normalize-space(@key)='time'][normalize-space(.)]">
        <EventTime>
          <TimeCreated>
            <xsl:value-of select="stroom:format-date((let $v := (*[normalize-space(@key)='time'])[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
          </TimeCreated>
        </EventTime>
      </xsl:if>
      <xsl:variable name="payload_user" select="mcp:parse-xml((*[normalize-space(@key)='payload'])[1])//*:User[normalize-space(.)]"/>
      <EventSource>
        <System>
          <Name>GW</Name>
          <Environment>T</Environment>
        </System>
        <Generator>gw</Generator>
        <Device>
          <HostName>gw</HostName>
        </Device>
        <xsl:if test="$payload_user">
          <User>
            <Id>
              <xsl:value-of select="$payload_user[1]"/>
            </Id>
          </User>
        </xsl:if>
      </EventSource>
      <EventDetail>
        <TypeId>x</TypeId>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:if test="$payload_user">
            <User>
              <Id>
                <xsl:value-of select="$payload_user[1]"/>
              </Id>
            </User>
          </xsl:if>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
</xsl:stylesheet>
