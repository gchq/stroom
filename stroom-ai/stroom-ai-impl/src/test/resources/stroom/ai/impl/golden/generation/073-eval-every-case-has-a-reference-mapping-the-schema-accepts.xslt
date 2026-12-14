<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="records:2" exclude-result-prefixes="stroom xs mcp">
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
    <xsl:variable name="type" select="data[normalize-space(@name)='type']/@value[normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="$type = 'traffic'">
        <xsl:apply-templates select="." mode="event_type_traffic"/>
      </xsl:when>
      <xsl:when test="$type = 'event' and data[normalize-space(@name)='subtype']/@value = 'system'">
        <xsl:apply-templates select="." mode="event_type_admin_login"/>
      </xsl:when>
      <xsl:when test="$type = 'utm'">
        <xsl:apply-templates select="." mode="event_type_ips"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('type=', string(($type)[1])), concat('subtype=', string((data[normalize-space(@name)='subtype']/@value[normalize-space(.)])[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('action', 'attack', 'date', 'devname', 'dstip', 'dstport', 'logid', 'msg', 'service', 'severity', 'srcip', 'srcport', 'status', 'subtype', 'time', 'type', 'tz', 'user'))][descendant-or-self::data/@value[normalize-space(.)]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'traffic': records where type = traffic. Writes a Network/Open event (TypeId Network-Traffic) from type,
       logid, srcip, srcport, dstip, dstport, service, action. -->
  <xsl:template match="node()" mode="event_type_traffic">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Network-Traffic</TypeId>
        <Description>The firewall logged a session</Description>
        <xsl:variable name="action" select="data[normalize-space(@name)='action']/@value[normalize-space(.)]"/>
        <xsl:variable name="dstport" select="data[normalize-space(@name)='dstport']/@value[normalize-space(.)]"/>
        <xsl:variable name="dstip" select="data[normalize-space(@name)='dstip']/@value[normalize-space(.)]"/>
        <xsl:variable name="srcport" select="data[normalize-space(@name)='srcport']/@value[normalize-space(.)]"/>
        <xsl:variable name="srcip" select="data[normalize-space(@name)='srcip']/@value[normalize-space(.)]"/>
        <xsl:if test="$srcip or $srcport or $dstip or $dstport or $action[1] = ('accept', 'deny') or data[normalize-space(@name)='type']/@value[normalize-space(.)] or data[normalize-space(@name)='logid']/@value[normalize-space(.)] or data[normalize-space(@name)='service']/@value[normalize-space(.)]">
          <Network>
            <Open>
              <xsl:if test="$srcip or $srcport">
                <Source>
                  <xsl:if test="$srcip">
                    <Device>
                      <IPAddress>
                        <xsl:value-of select="$srcip[1]"/>
                      </IPAddress>
                    </Device>
                  </xsl:if>
                  <xsl:if test="$srcport">
                    <Port>
                      <xsl:value-of select="$srcport[1]"/>
                    </Port>
                  </xsl:if>
                </Source>
              </xsl:if>
              <xsl:if test="$dstip or $dstport">
                <Destination>
                  <xsl:if test="$dstip">
                    <Device>
                      <IPAddress>
                        <xsl:value-of select="$dstip[1]"/>
                      </IPAddress>
                    </Device>
                  </xsl:if>
                  <xsl:if test="$dstport">
                    <Port>
                      <xsl:value-of select="$dstport[1]"/>
                    </Port>
                  </xsl:if>
                </Destination>
              </xsl:if>
              <xsl:if test="$action[1] = ('accept', 'deny')">
                <Outcome>
                  <Permitted>
                    <xsl:value-of select="if ($action[1] = 'accept') then 'true' else 'false'"/>
                  </Permitted>
                </Outcome>
              </xsl:if>
              <xsl:sequence select="mcp:data('type', data[normalize-space(@name)='type']/@value)"/>
              <xsl:sequence select="mcp:data('logid', data[normalize-space(@name)='logid']/@value)"/>
              <xsl:sequence select="mcp:data('service', data[normalize-space(@name)='service']/@value)"/>
            </Open>
          </Network>
        </xsl:if>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'admin-login': records where type = event and subtype = system. Writes an Authenticate event (TypeId
       Authenticate-AdminLogon) from type, subtype, logid, user, status, msg. -->
  <xsl:template match="node()" mode="event_type_admin_login">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-AdminLogon</TypeId>
        <xsl:if test="data[normalize-space(@name)='msg']/@value[normalize-space(.)]">
          <Description>
            <xsl:value-of select="(data[normalize-space(@name)='msg']/@value)[1]"/>
          </Description>
        </xsl:if>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:if test="data[normalize-space(@name)='user']/@value[normalize-space(.)]">
            <User>
              <Id>
                <xsl:value-of select="(data[normalize-space(@name)='user']/@value)[1]"/>
              </Id>
            </User>
          </xsl:if>
          <xsl:if test="(data[normalize-space(@name)='status']/@value)[1] = ('success', 'failed')">
            <Outcome>
              <Success>
                <xsl:value-of select="if ((data[normalize-space(@name)='status']/@value)[1] = 'success') then 'true' else 'false'"/>
              </Success>
            </Outcome>
          </xsl:if>
          <xsl:sequence select="mcp:data('type', data[normalize-space(@name)='type']/@value)"/>
          <xsl:sequence select="mcp:data('subtype', data[normalize-space(@name)='subtype']/@value)"/>
          <xsl:sequence select="mcp:data('logid', data[normalize-space(@name)='logid']/@value)"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'ips': records where type = utm. Writes an Alert event (TypeId Alert-Intrusion) from type, logid,
       severity, attack, action. -->
  <xsl:template match="node()" mode="event_type_ips">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Alert-Intrusion</TypeId>
        <Description>The firewall detected an intrusion attempt</Description>
        <Alert>
          <Type>Other</Type>
          <xsl:variable name="severity" select="data[normalize-space(@name)='severity']/@value[normalize-space(.)]"/>
          <Severity>
            <xsl:value-of select="if ($severity[1] = 'critical') then 'Critical' else if ($severity[1] = 'high') then 'Major' else if ($severity[1] = 'medium') then 'Minor' else 'Info'"/>
          </Severity>
          <xsl:if test="data[normalize-space(@name)='attack']/@value[normalize-space(.)]">
            <Description>
              <xsl:value-of select="(data[normalize-space(@name)='attack']/@value)[1]"/>
            </Description>
          </xsl:if>
          <xsl:sequence select="mcp:data('type', data[normalize-space(@name)='type']/@value)"/>
          <xsl:sequence select="mcp:data('logid', data[normalize-space(@name)='logid']/@value)"/>
          <xsl:sequence select="mcp:data('action', data[normalize-space(@name)='action']/@value)"/>
          <xsl:sequence select="mcp:data('severity', $severity)"/>
        </Alert>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'traffic', 'admin-login', 'ips' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:variable name="event_time_time_created" select="concat(data[@name='date']/@value, 'T', data[@name='time']/@value, data[@name='tz']/@value)[normalize-space(.)]"/>
    <xsl:if test="exists($event_time_time_created)">
      <EventTime>
        <TimeCreated>
          <xsl:if test="count($event_time_time_created) gt 1">
            <xsl:sequence select="stroom:log('WARN', concat('Several values (', count($event_time_time_created), ') for ', 'EventTime/TimeCreated, only the first written (repeat: true writes each): record ', stroom:record-no()))"/>
          </xsl:if>
          <xsl:value-of select="stroom:format-date((let $v := $event_time_time_created[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssXX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'traffic', 'admin-login', 'ips' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>FortiGate</Name>
        <Environment>Eval</Environment>
      </System>
      <Generator>FortiOS</Generator>
      <xsl:if test="data[normalize-space(@name)='devname']/@value[normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="(data[normalize-space(@name)='devname']/@value)[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:if test="data[normalize-space(@name)='srcip']/@value[normalize-space(.)]">
        <Client>
          <IPAddress>
            <xsl:value-of select="(data[normalize-space(@name)='srcip']/@value)[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <xsl:if test="data[normalize-space(@name)='user']/@value[normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(data[normalize-space(@name)='user']/@value)[1]"/>
          </Id>
        </User>
      </xsl:if>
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
