<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fn="http://www.w3.org/2005/xpath-functions" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="http://www.w3.org/2013/XSL/json" exclude-result-prefixes="stroom xs fn mcp">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:template match="/">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="/map/map" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <!-- Fields of the record no rule reads are logged (mcp_unread_fields) -->
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:variable name="src_parts" select="analyze-string(string((*[normalize-space(@key)='message'])[1]), 'src=(\S+)')"/>
    <xsl:variable name="src" select="$src_parts/fn:match//fn:group[@nr=1][normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="$src">
        <xsl:apply-templates select="." mode="event_type_connection"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="." mode="event_type_other"/>
        <xsl:call-template name="mcp_log_kind">
          <xsl:with-param name="group" select="concat('other|', string-join((string(($src)[1])), '|'))"/>
          <xsl:with-param name="line" select="concat('Kept as Unknown by rule ''other'': record ', $record-no, ' (', string-join((concat('src=', string(($src)[1]))), ' | '), ')')"/>
        </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('desc', 'host', 'message', 'ts', 'user'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- mcp_log_kind: a record a rule keeps as Unknown on purpose, or a catch-all rule takes, logged once a stream for
       each kind (the rule and the values the rules test) -->
  <xsl:template name="mcp_log_kind">
    <xsl:param name="group"/>
    <xsl:param name="line"/>
    <xsl:if test="not(string(stroom:get(concat('mcp-kind:', $group))))">
      <xsl:value-of select="stroom:put(concat('mcp-kind:', $group), 'y')"/>
      <xsl:sequence select="stroom:log('INFO', $line)"/>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'connection': records where src present. Writes a Network/Open event (TypeId connection) from src, dst
       (extracted from message). -->
  <xsl:template match="node()" mode="event_type_connection">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>connection</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <xsl:variable name="message" select="*[normalize-space(@key)='message'][normalize-space(.)]"/>
        <xsl:variable name="dst_parts" select="analyze-string(string($message[1]), 'dst=(\S+)')"/>
        <xsl:variable name="dst" select="$dst_parts/fn:match//fn:group[@nr=1][normalize-space(.)]"/>
        <xsl:variable name="src_parts" select="analyze-string(string($message[1]), 'src=(\S+)')"/>
        <xsl:variable name="src" select="$src_parts/fn:match//fn:group[@nr=1][normalize-space(.)]"/>
        <xsl:if test="$src or $dst">
          <Network>
            <Open>
              <xsl:if test="$src">
                <Source>
                  <Device>
                    <IPAddress>
                      <xsl:value-of select="$src[1]"/>
                    </IPAddress>
                  </Device>
                </Source>
              </xsl:if>
              <xsl:if test="$dst">
                <Destination>
                  <Device>
                    <IPAddress>
                      <xsl:value-of select="$dst[1]"/>
                    </IPAddress>
                  </Device>
                </Destination>
              </xsl:if>
            </Open>
          </Network>
        </xsl:if>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'other': records no other rule matches. Writes an Unknown event (TypeId other) from message. Unknown on
       purpose: lines with no addresses carry no activity. -->
  <xsl:template match="node()" mode="event_type_other">
    <!-- other: EventDetail/Unknown on purpose: lines with no addresses carry no activity -->
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>other</TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Unknown>
          <Data Name="message" Value="{(*[normalize-space(@key)='message'])[1]}"/>
        </Unknown>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'connection', 'other' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="*[normalize-space(@key)='ts'][normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="(*[normalize-space(@key)='ts'])[1]"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'connection', 'other' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>App</Name>
        <Environment>Dev</Environment>
      </System>
      <Generator>app</Generator>
      <xsl:if test="*[normalize-space(@key)='host'][normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="(*[normalize-space(@key)='host'])[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:if test="*[normalize-space(@key)='user'][normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(*[normalize-space(@key)='user'])[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- description: shared by the rules 'connection', 'other' -->
  <xsl:template match="node()" mode="description">
    <xsl:if test="*[normalize-space(@key)='desc'][normalize-space(.)]">
      <Description>
        <xsl:value-of select="(*[normalize-space(@key)='desc'])[1]"/>
      </Description>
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
