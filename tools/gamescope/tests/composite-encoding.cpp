#include "composite_encoding.h"

#include <cassert>

int main()
{
	assert( composite_encodes_output( true, true ) );
	assert( composite_encodes_output( true, false ) );
	assert( composite_encodes_output( false, false ) );
	assert( !composite_encodes_output( false, true ) );
}
