/*
 * lxI2c.c
 *
 *  Created on: Apr 21, 2012
 *      Author: wim
 */
#include <stdio.h>
#include <unistd.h>
#include <sys/ioctl.h>
#include <errno.h>
#include <string.h>
#include <stdint.h>
#include <fcntl.h>

#include "dbgprint.h"
#include "lxScribo.h"
#include "NXP_I2C.h" /* for the error codes */

/* workaround for systems which do not have the header file linux/i2c-dev.h properly installed */
#ifndef I2C_SLAVE
#define I2C_SLAVE	0x0703
#define I2C_SLAVE_FORCE	0x0706
#endif

#ifdef I2C_FORCE
#define I2C_SLAVE_ACCESS I2C_SLAVE_FORCE
#else
#define I2C_SLAVE_ACCESS I2C_SLAVE
#endif


int i2c_trace=0;
static   char filename[FILENAME_MAX];

static void hexdump(int num_write_bytes, const unsigned char * data)
{
	int i;

	for(i=0;i<num_write_bytes;i++)
	{
		PRINT("0x%02x ", data[i]);
	}

}

static void  lxI2cSlave(int fd, int slave)
{
    // open the slave
    int res = ioctl(fd, I2C_SLAVE_ACCESS, slave);
    if ( res < 0 ) {
        /* TODO ERROR HANDLING; you can check errno to see what went wrong */
        ERRORMSG("Can't open i2c slave:0x%02x\n", slave);
        _exit(res);
    }

    if (i2c_trace) PRINT("I2C slave=0x%02x\n", slave);

}

/* SC42158
 *  Remove slave checking and use the address from the transaction.
 */
static int lxI2cWriteRead(int fd, int NrOfWriteBytes, const uint8_t * WriteData,
		int NrOfReadBytes, uint8_t * ReadData, unsigned int *pError) {
	int ln = -1;

	lxI2cSlave(fd, WriteData[0]>>1 );

	if (NrOfWriteBytes & i2c_trace) {
		PRINT("W %d:", NrOfWriteBytes);
		hexdump (NrOfWriteBytes, WriteData);
		PRINT("\n");
	}

	/*
	 * Galaxy J3 2017: the Exynos 7570 hsi2c_0 driver cannot refill its 64-byte FIFO within one transfer, so
	 * transfers above ~64 bytes time out. Large transfers only target the TFA DSP memory data register
	 * (CF_MEM, auto-incrementing), so split them into J3_I2C_CHUNK data bytes (a multiple of the 3-byte DSP
	 * word) and resend the register address in front of every chunk.
	 */
#define J3_I2C_CHUNK 60
	if (NrOfWriteBytes > 2) {
		int total = NrOfWriteBytes - 2, done = 0;
		if (total <= J3_I2C_CHUNK) {
			ln = write(fd, &WriteData[1],  NrOfWriteBytes - 1);
		} else {
			/*
			 * TFA DSP memory records start at CF_MAD (0x71): 2 address bytes, then the data streams into
			 * CF_MEM (0x72), where the register pointer stays. So the first chunk keeps 0x71 + address,
			 * and the following ones continue at 0x72 (the DSP memory address auto-increments).
			 */
			uint8_t buf[1 + J3_I2C_CHUNK];
			uint8_t reg = WriteData[1];
			int first = 1;
			while (done < total) {
				int max = J3_I2C_CHUNK;
				int n;
				if (first && reg == 0x71)
					max = 2 + ((J3_I2C_CHUNK - 2) / 12) * 12; /* PMEM words are 4 bytes, XMEM 3 */
				n = total - done > max ? max : total - done;
				buf[0] = reg;
				memcpy(&buf[1], &WriteData[2 + done], n);
				ln = write(fd, buf, 1 + n);
				if (ln < 0)
					break;
				done += n;
				if (first && reg == 0x71)
					reg = 0x72;
				first = 0;
			}
			if (ln >= 0)
				ln = NrOfWriteBytes - 1;
		}
	}

	if (NrOfReadBytes) { // bigger
		int total = NrOfReadBytes - 1, done = 0;
		while (done < total) {
			int n = total - done > J3_I2C_CHUNK ? J3_I2C_CHUNK : total - done;
			ln = write(fd, &WriteData[1],1); //write sub address
			if ( ln < 0 ) {
				*pError = NXP_I2C_NoAck; /* treat all errors as nack */
				break;
			}
			ln = read(fd,  &ReadData[1 + done], n);
			if (ln < 0)
				break;
			done += n;
		}
		if (ln >= 0)
			ln = NrOfReadBytes - 1;
	}

	if (NrOfReadBytes & i2c_trace) {
		PRINT("R %d:", NrOfReadBytes);
		hexdump (NrOfReadBytes, ReadData);
		PRINT("\n");
	}

	if ( ln < 0 ) {
		*pError = NXP_I2C_NoAck; /* treat all errors as nack */
		perror("i2c slave error");
	} else {
		*pError = NXP_I2C_Ok;
	}

	return ln+1;
}


/*
 * SC42158
 *  Slave is set in the transaction call.
 */
static int lxI2cInit(char *devname)
{
    static int fd=-1;

    if ( devname )
    	strncpy(filename, devname, FILENAME_MAX-1);

//    if ( lxScribo_verbose ) TODO
//    	printf("Opening serial Scribo connection on %d\n", filename);

    if (fd != -1 )
    	if (close(fd) )
    		_exit(1);

	fd = open(filename, O_RDWR | O_NONBLOCK | O_EXCL, 0);
	if (fd < 0) {
		ERRORMSG("Can't open i2c bus:%s\n", filename);
		_exit(1);
	}

	return fd;
}

/*
 * Close an opened device
 * Return success (0) or fail (-1)
 */
static int lxI2cClose(int fd)
{
    (void)fd; /* avoid warning */
	return 0;
}

static int lxI2cVersion(char *buffer, int fd)
{
    (void)fd; /* avoid warning */
    (void)buffer; /* avoid warning */
    PRINT("Not implemented! \n");
	return 0;
}

static int lxI2cGetPin(int fd, int pin)
{
    (void)fd; /* avoid warning */
    (void)pin; /* avoid warning */
    PRINT("Not implemented! \n");
	return 0;
}

static int lxI2cSetPin(int fd, int pin, int value)
{
    (void)fd; /* avoid warning */
    (void)pin; /* avoid warning */
    (void)value; /* avoid warning */
    PRINT("Not implemented! \n");
	return 0;
}

const struct nxp_i2c_device lxI2c_device = {
	lxI2cInit,
	lxI2cWriteRead,
	lxI2cVersion,
	lxI2cSetPin,
	lxI2cGetPin,
	lxI2cClose
};
