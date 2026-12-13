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
    <xsl:apply-templates select="*[normalize-space(@key)='Records']/*" mode="item">
      <xsl:with-param name="record" select="." tunnel="yes"/>
      <xsl:with-param name="record-no" select="$record-no" tunnel="yes"/>
    </xsl:apply-templates>
    <xsl:call-template name="mcp_unread_fields"/>
  </xsl:template>
  <xsl:template match="*" mode="item">
    <xsl:param name="record-no" tunnel="yes"/>
    <xsl:variable name="event_name" select="*[normalize-space(@key)='eventName'][normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="mcp:values($event_name) = 'ConsoleLogin'">
        <xsl:apply-templates select="." mode="event_type_console_login"/>
      </xsl:when>
      <xsl:when test="mcp:values($event_name) = 'GetObject'">
        <xsl:apply-templates select="." mode="event_type_object_read"/>
      </xsl:when>
      <xsl:when test="mcp:values($event_name) = 'DeleteObject'">
        <xsl:apply-templates select="." mode="event_type_object_delete"/>
      </xsl:when>
      <xsl:when test="mcp:values($event_name) = 'CreateUser'">
        <xsl:apply-templates select="." mode="event_type_user_create"/>
      </xsl:when>
      <xsl:when test="mcp:values($event_name) = 'PutBucketPolicy'">
        <xsl:apply-templates select="." mode="event_type_policy_change"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('eventName=', string(($event_name)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('ConsoleLogin', 'Records', 'awsRegion', 'bucketName', 'errorCode', 'eventName', 'eventSource', 'eventTime', 'key', 'requestParameters', 'responseElements', 'sourceIPAddress', 'userIdentity', 'userName'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'console-login': records where eventName = ConsoleLogin. Writes an Authenticate event (TypeId
       Authenticate-ConsoleLogon) from eventName, userIdentity.userName, responseElements.ConsoleLogin. -->
  <xsl:template match="node()" mode="event_type_console_login">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-ConsoleLogon</TypeId>
        <Description>A user signed in to the console</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:if test="*[normalize-space(@key)='userIdentity']/*[normalize-space(@key)='userName'][normalize-space(.)]">
            <User>
              <Id>
                <xsl:value-of select="(*[normalize-space(@key)='userIdentity']/*[normalize-space(@key)='userName'])[1]"/>
              </Id>
            </User>
          </xsl:if>
          <xsl:if test="(*[normalize-space(@key)='responseElements']/*[normalize-space(@key)='ConsoleLogin'])[1] = ('Success', 'Failure')">
            <Outcome>
              <Success>
                <xsl:value-of select="if ((*[normalize-space(@key)='responseElements']/*[normalize-space(@key)='ConsoleLogin'])[1] = 'Success') then 'true' else 'false'"/>
              </Success>
            </Outcome>
          </xsl:if>
          <xsl:sequence select="mcp:data('eventName', *[normalize-space(@key)='eventName'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'object-read': records where eventName = GetObject. Writes a View event (TypeId View-Object) from
       eventName, requestParameters.key, requestParameters.bucketName, errorCode. -->
  <xsl:template match="node()" mode="event_type_object_read">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>View-Object</TypeId>
        <Description>An object was read from a bucket</Description>
        <View>
          <xsl:apply-templates select="." mode="object"/>
          <xsl:sequence select="mcp:data('eventName', *[normalize-space(@key)='eventName'])"/>
          <xsl:sequence select="mcp:data('bucket', *[normalize-space(@key)='requestParameters']/*[normalize-space(@key)='bucketName'])"/>
          <xsl:sequence select="mcp:data('error', *[normalize-space(@key)='errorCode'])"/>
        </View>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'object-delete': records where eventName = DeleteObject. Writes a Delete event (TypeId Delete-Object) from
       eventName, requestParameters.key, requestParameters.bucketName, errorCode. -->
  <xsl:template match="node()" mode="event_type_object_delete">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Delete-Object</TypeId>
        <Description>An object was deleted from a bucket</Description>
        <Delete>
          <xsl:apply-templates select="." mode="object"/>
          <xsl:sequence select="mcp:data('eventName', *[normalize-space(@key)='eventName'])"/>
          <xsl:sequence select="mcp:data('bucket', *[normalize-space(@key)='requestParameters']/*[normalize-space(@key)='bucketName'])"/>
          <xsl:sequence select="mcp:data('error', *[normalize-space(@key)='errorCode'])"/>
        </Delete>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'user-create': records where eventName = CreateUser. Writes a Create event (TypeId Create-User) from
       eventName, requestParameters.userName, errorCode. -->
  <xsl:template match="node()" mode="event_type_user_create">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Create-User</TypeId>
        <Description>A user was created</Description>
        <Create>
          <Object>
            <Type>IAM user</Type>
            <xsl:if test="*[normalize-space(@key)='requestParameters']/*[normalize-space(@key)='userName'][normalize-space(.)]">
              <Id>
                <xsl:value-of select="(*[normalize-space(@key)='requestParameters']/*[normalize-space(@key)='userName'])[1]"/>
              </Id>
            </xsl:if>
          </Object>
          <xsl:sequence select="mcp:data('eventName', *[normalize-space(@key)='eventName'])"/>
          <xsl:sequence select="mcp:data('error', *[normalize-space(@key)='errorCode'])"/>
        </Create>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'policy-change': records where eventName = PutBucketPolicy. Writes an Update event (TypeId
       Update-BucketPolicy) from eventName, requestParameters.bucketName, errorCode. -->
  <xsl:template match="node()" mode="event_type_policy_change">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Update-BucketPolicy</TypeId>
        <Description>A bucket's policy was changed</Description>
        <Update>
          <After>
            <Object>
              <Type>S3 bucket policy</Type>
              <xsl:if test="*[normalize-space(@key)='requestParameters']/*[normalize-space(@key)='bucketName'][normalize-space(.)]">
                <Id>
                  <xsl:value-of select="(*[normalize-space(@key)='requestParameters']/*[normalize-space(@key)='bucketName'])[1]"/>
                </Id>
              </xsl:if>
            </Object>
          </After>
          <xsl:sequence select="mcp:data('eventName', *[normalize-space(@key)='eventName'])"/>
          <xsl:sequence select="mcp:data('error', *[normalize-space(@key)='errorCode'])"/>
        </Update>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'console-login', 'object-read', 'object-delete', 'user-create', 'policy-change' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="*[normalize-space(@key)='eventTime'][normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (*[normalize-space(@key)='eventTime'])[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'console-login', 'object-read', 'object-delete', 'user-create',
       'policy-change' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>AWS CloudTrail</Name>
        <Environment>Eval</Environment>
      </System>
      <xsl:if test="*[normalize-space(@key)='eventSource'][normalize-space(.)]">
        <Generator>
          <xsl:value-of select="(*[normalize-space(@key)='eventSource'])[1]"/>
        </Generator>
      </xsl:if>
      <xsl:if test="*[normalize-space(@key)='awsRegion'][normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="(*[normalize-space(@key)='awsRegion'])[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:variable name="source_ip_address" select="*[normalize-space(@key)='sourceIPAddress'][normalize-space(.)]"/>
      <xsl:variable name="source_service_parts" select="analyze-string(string($source_ip_address[1]), '^([a-z][\w.-]*\.amazonaws\.com)$')"/>
      <xsl:variable name="source_service" select="$source_service_parts/fn:match//fn:group[@nr=1][normalize-space(.)]"/>
      <xsl:variable name="source_ip_parts" select="analyze-string(string($source_ip_address[1]), '^(\d{1,3}(?:\.\d{1,3}){3})$')"/>
      <xsl:variable name="source_ip" select="$source_ip_parts/fn:match//fn:group[@nr=1][normalize-space(.)]"/>
      <xsl:if test="$source_ip or $source_service">
        <Client>
          <xsl:if test="$source_service">
            <HostName>
              <xsl:value-of select="$source_service[1]"/>
            </HostName>
          </xsl:if>
          <xsl:if test="$source_ip">
            <IPAddress>
              <xsl:value-of select="$source_ip[1]"/>
            </IPAddress>
          </xsl:if>
        </Client>
      </xsl:if>
      <xsl:if test="*[normalize-space(@key)='userIdentity']/*[normalize-space(@key)='userName'][normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(*[normalize-space(@key)='userIdentity']/*[normalize-space(@key)='userName'])[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- object: shared by the rules 'object-read', 'object-delete' -->
  <xsl:template match="node()" mode="object">
    <Object>
      <Type>S3 object</Type>
      <xsl:if test="*[normalize-space(@key)='requestParameters']/*[normalize-space(@key)='key'][normalize-space(.)]">
        <Id>
          <xsl:value-of select="(*[normalize-space(@key)='requestParameters']/*[normalize-space(@key)='key'])[1]"/>
        </Id>
      </xsl:if>
    </Object>
  </xsl:template>
  <xsl:function name="mcp:data" as="element()?">
    <!-- A Data entry, Name and Value, when the value is present (not blank) -->
    <xsl:param name="name" as="xs:string"/>
    <xsl:param name="value" as="item()*"/>
    <xsl:if test="exists($value[normalize-space(.)])">
      <Data Name="{$name}" Value="{$value[1]}"/>
    </xsl:if>
  </xsl:function>
  <xsl:function name="mcp:values" as="node()*">
    <!-- A field's values: an array's items, or the field itself; blanks left out -->
    <xsl:param name="field" as="node()*"/>
    <xsl:sequence select="$field/(if (self::*:array) then * else .)[normalize-space(.)]"/>
  </xsl:function>
</xsl:stylesheet>
