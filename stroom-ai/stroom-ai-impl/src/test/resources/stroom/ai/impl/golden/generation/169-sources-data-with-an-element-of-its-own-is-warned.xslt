<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:map="http://www.w3.org/2005/xpath-functions/map" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="records:2" exclude-result-prefixes="stroom xs map mcp">
  <xsl:variable name="user_names_map" select="map:merge(for $line in tokenize(stroom:dictionary('User names'), '\r?\n')[contains(., '=')] return map{normalize-space(substring-before($line, '=')): normalize-space(substring-after($line, '='))})"/>
  <xsl:variable name="vip_users_list" select="tokenize(stroom:dictionary('VIP users'), '\r?\n') ! normalize-space(.)"/>
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:template match="records">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="record" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <!-- Fields of the record no rule reads are logged (mcp_unread_fields) -->
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:variable name="user" select="data[normalize-space(@name)='user']/@value[normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="$user = $vip_users_list">
        <xsl:apply-templates select="." mode="event_type_vip"/>
        <xsl:call-template name="mcp_log_kind">
          <xsl:with-param name="group" select="concat('vip|', string-join((string(($user)[1])), '|'))"/>
          <xsl:with-param name="line" select="concat('Kept as Unknown by rule ''vip'': record ', $record-no, ' (', string-join((concat('user=', string(($user)[1]))), ' | '), ')')"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="." mode="event_type_other"/>
        <xsl:call-template name="mcp_log_kind">
          <xsl:with-param name="group" select="concat('other|', string-join((string(($user)[1])), '|'))"/>
          <xsl:with-param name="line" select="concat('Caught by rule ''other'': record ', $record-no, ' (', string-join((concat('user=', string(($user)[1]))), ' | '), ')')"/>
        </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('host', 'hostname', 'time', 'user'))][descendant-or-self::data/@value[normalize-space(.)]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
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
  <!-- Rule 'vip': records where user in the dictionary VIP users. Writes an Unknown event (TypeId vip) from user.
       Unknown on purpose: a VIP list match has no action of its own. -->
  <xsl:template match="node()" mode="event_type_vip">
    <!-- vip: EventDetail/Unknown on purpose: a VIP list match has no action of its own -->
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>vip</TypeId>
        <Unknown>
          <Data Name="u" Value="{(data[normalize-space(@name)='user']/@value)[1]}"/>
        </Unknown>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'other': records no other rule matches. Writes an Unknown event (TypeId x) from user. -->
  <xsl:template match="node()" mode="event_type_other">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>x</TypeId>
        <Unknown>
          <Data Name="u" Value="{(data[normalize-space(@name)='user']/@value)[1]}"/>
          <Data Name="source_ip" Value="{(data[normalize-space(@name)='user']/@value)[1]}"/>
        </Unknown>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'vip', 'other' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="data[normalize-space(@name)='time']/@value[normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="(data[normalize-space(@name)='time']/@value)[1]"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'vip', 'other' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>A</Name>
        <Environment>D</Environment>
      </System>
      <Generator>g</Generator>
      <xsl:if test="exists(((data[normalize-space(@name)='hostname']/@value, data[normalize-space(@name)='host']/@value)[normalize-space(.)][1])[normalize-space(.)])">
        <Device>
          <HostName>
            <xsl:value-of select="lower-case(((data[normalize-space(@name)='hostname']/@value, data[normalize-space(@name)='host']/@value)[normalize-space(.)][1])[1])"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:variable name="user" select="data[normalize-space(@name)='user']/@value[normalize-space(.)]"/>
      <xsl:if test="$user">
        <Client>
          <IPAddress>
            <xsl:value-of select="$user[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <User>
        <xsl:if test="$user">
          <Id>
            <xsl:value-of select="replace(replace($user[1], '^[^\\]*\\', ''), '@.*$', '')"/>
          </Id>
        </xsl:if>
        <Name>
          <xsl:value-of select="if (exists(($user_names_map?(string((data[normalize-space(@name)='user']/@value)[1])))[normalize-space(.)])) then ($user_names_map?(string((data[normalize-space(@name)='user']/@value)[1]))) else 'unknown'"/>
        </Name>
        <xsl:if test="$user and matches(string(($user)[1]), '[\\@]')">
          <Domain>
            <xsl:value-of select="replace($user[1], '^(?:([^\\]*)\\.*|[^@]*@(.*))$', '$1$2')"/>
          </Domain>
        </xsl:if>
        <xsl:if test="exists((stroom:lookup('USER_TO_ORG', string((data[normalize-space(@name)='user']/@value)[1]))//*:org)[normalize-space(.)])">
          <UserDetails>
            <Organisation>
              <xsl:value-of select="(stroom:lookup('USER_TO_ORG', string((data[normalize-space(@name)='user']/@value)[1]))//*:org)"/>
            </Organisation>
          </UserDetails>
        </xsl:if>
      </User>
    </EventSource>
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
